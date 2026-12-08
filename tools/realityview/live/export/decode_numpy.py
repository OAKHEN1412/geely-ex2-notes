"""
Plain-numpy YOLO11 head decoder + NMS that mirrors ultralytics.utils.ops.non_max_suppression (multi_label=False) followed by scale_boxes
for rv3's input (640x380 view letterboxed into 384x640).  The Java port (Detector.java in live/geom-java) does the same steps.

Steps (identical order to ultralytics):
 1. head output -> (N, 4+nc): boxes xywh (input pixels), then per-class scores
 2. per anchor: best class over ALL nc classes (not only the 6 we keep!), keep if best score > conf
 3. keep only anchors whose best class is in `classes`
 4. xywh -> xyxy, greedy NMS (iou threshold, agnostic or per class), top max_det
 5. subtract letterbox pad, clip to the 640x380 view domain
"""
import numpy as np

IN_W, IN_H, YW, YH = 640, 384, 640, 380
KEEP = (0, 1, 2, 3, 5, 7)           # person bicycle car motorcycle bus truck


def head_to_anchors(out, scale_to_pixels=True):
    """accepts (1,4+nc,N) or (1,N,4+nc) [or w/o batch]; returns (N, 4+nc) float32 with xywh in input pixels"""
    a = np.asarray(out, np.float32)
    if a.ndim == 3: a = a[0]
    if a.shape[0] < a.shape[1]: a = a.T                      # (4+nc, N) -> (N, 4+nc)
    a = a.copy()
    if scale_to_pixels and a[:, :4].max() <= 2.0:             # some tflite exports give normalised boxes
        a[:, [0, 2]] *= IN_W; a[:, [1, 3]] *= IN_H
    return a


def iou_one(b, rest):
    x1 = np.maximum(b[0], rest[:, 0]); y1 = np.maximum(b[1], rest[:, 1]); x2 = np.minimum(b[2], rest[:, 2]); y2 = np.minimum(b[3], rest[:, 3])
    inter = np.clip(x2 - x1, 0, None) * np.clip(y2 - y1, 0, None)
    ua = (b[2] - b[0]) * (b[3] - b[1]) + (rest[:, 2] - rest[:, 0]) * (rest[:, 3] - rest[:, 1]) - inter
    return inter / np.maximum(ua, 1e-9)


def nms(boxes, scores, cls, iou_thr, agnostic):
    order = np.argsort(-scores, kind="stable"); keep = []
    off = 0 if agnostic else cls.astype(np.float32)[:, None] * 7680.0          # ultralytics max_wh offset trick
    bb = boxes + off
    while len(order):
        i = order[0]; keep.append(i)
        if len(order) == 1: break
        ious = iou_one(bb[i], bb[order[1:]])
        order = order[1:][ious <= iou_thr]
    return np.array(keep, int)


def decode(out, conf=0.35, iou=0.7, classes=KEEP, agnostic=True, max_det=300, pad_top=(IN_H - YH) // 2):
    """returns (K,6) float32: x1,y1,x2,y2 (640x380 view domain), conf, cls"""
    a = head_to_anchors(out)
    sc = a[:, 4:]
    j = sc.argmax(1); c = sc[np.arange(len(a)), j]
    m = (c > conf) & np.isin(j, classes)
    a, c, j = a[m], c[m], j[m]
    if not len(a): return np.zeros((0, 6), np.float32)
    xy, wh = a[:, :2], a[:, 2:4]
    box = np.concatenate([xy - wh / 2, xy + wh / 2], 1)
    keep = nms(box, c, j, iou, agnostic)[:max_det]
    box, c, j = box[keep], c[keep], j[keep]
    box[:, [1, 3]] -= pad_top
    box[:, [0, 2]] = box[:, [0, 2]].clip(0, YW); box[:, [1, 3]] = box[:, [1, 3]].clip(0, YH)
    return np.concatenate([box, c[:, None], j[:, None].astype(np.float32)], 1).astype(np.float32)


# ---------------------------------------------------------------- "split" head (box_dist [1,64,N] DFL logits, cls_logits [1,80,N]) used by the int8 models
STRIDES = (8, 16, 32)


def anchors_for(h=IN_H, w=IN_W, strides=STRIDES):
    pts, st = [], []
    for s in strides:
        gy, gx = np.meshgrid(np.arange(h // s) + 0.5, np.arange(w // s) + 0.5, indexing="ij")
        pts.append(np.stack([gx.ravel(), gy.ravel()], 1)); st.append(np.full(len(gx.ravel()), s, np.float32))
    return np.concatenate(pts).astype(np.float32), np.concatenate(st)


def decode_split(box_dist, cls_logits, conf=0.35, iou=0.7, classes=KEEP, agnostic=True, max_det=300, pad_top=(IN_H - YH) // 2):
    """box_dist (1,64,N) / cls_logits (1,80,N) (any batch/transposed layout) -> (K,6) like decode().  Candidates are chosen on the class logit first
    (sigmoid is monotonic: argmax over logits == argmax over probabilities), then DFL + anchor decode only for survivors."""
    bd = np.asarray(box_dist, np.float32); cl = np.asarray(cls_logits, np.float32)
    bd = bd[0] if bd.ndim == 3 else bd; cl = cl[0] if cl.ndim == 3 else cl
    if bd.shape[0] != 64: bd = bd.T
    if cl.shape[0] != 80: cl = cl.T
    j = cl.argmax(0); m = cl[j, np.arange(cl.shape[1])]
    p = 1.0 / (1.0 + np.exp(-m.astype(np.float64)))
    sel = (p > conf) & np.isin(j, classes)
    idx = np.nonzero(sel)[0]
    if not len(idx): return np.zeros((0, 6), np.float32)
    anc, st = anchors_for()
    d = bd[:, idx].reshape(4, 16, len(idx)).astype(np.float64)
    e = np.exp(d - d.max(1, keepdims=True)); e /= e.sum(1, keepdims=True)
    dist = (e * np.arange(16)[None, :, None]).sum(1)                        # (4, K): l, t, r, b in stride units
    a = anc[idx].astype(np.float64); s = st[idx].astype(np.float64)
    box = np.stack([(a[:, 0] - dist[0]) * s, (a[:, 1] - dist[1]) * s, (a[:, 0] + dist[2]) * s, (a[:, 1] + dist[3]) * s], 1).astype(np.float32)
    c = p[idx].astype(np.float32); jj = j[idx]
    keep = nms(box, c, jj, iou, agnostic)[:max_det]
    box, c, jj = box[keep], c[keep], jj[keep]
    box[:, [1, 3]] -= pad_top
    box[:, [0, 2]] = box[:, [0, 2]].clip(0, YW); box[:, [1, 3]] = box[:, [1, 3]].clip(0, YH)
    return np.concatenate([box, c[:, None], jj[:, None].astype(np.float32)], 1).astype(np.float32)
