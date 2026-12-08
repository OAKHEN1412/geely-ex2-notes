"""
Numerical parity of the exported TFLite models vs the .pt, on 50 held-out view images (clips disjoint from the int8 calibration set).
Both sides go through the SAME numpy decoder (decode_numpy.py), so the numbers isolate export/quantisation error.
  * agreement @ operating point (conf 0.35 day / 0.55 night, agnostic NMS iou 0.7): .pt detections = reference
        recall = ref boxes matched (IoU>=0.5, same class) / ref boxes ; precision = tflite boxes matched / tflite boxes ; mean IoU of matches
  * AP50 of the tflite detections (conf>=0.05) against the .pt detections at 0.35 as pseudo ground truth (class-aware, 101-pt interpolation, mean over classes present)
run (tfl-venv):  _build/tfl-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/parity.py
"""
import glob, json, os, sys, time
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import decode_numpy as D

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..", ".."))
MODELS = os.path.join(REPO, "_build", "live_models")
DATA = os.path.join(REPO, "_build", "live_data")
PT = os.path.join(REPO, "_build", "models", "ex2_finetune_r2", "yolo11s_ex2_r2b.pt")


def iou_mat(a, b):
    x1 = np.maximum(a[:, None, 0], b[None, :, 0]); y1 = np.maximum(a[:, None, 1], b[None, :, 1]); x2 = np.minimum(a[:, None, 2], b[None, :, 2]); y2 = np.minimum(a[:, None, 3], b[None, :, 3])
    inter = np.clip(x2 - x1, 0, None) * np.clip(y2 - y1, 0, None)
    ua = ((a[:, 2] - a[:, 0]) * (a[:, 3] - a[:, 1]))[:, None] + ((b[:, 2] - b[:, 0]) * (b[:, 3] - b[:, 1]))[None, :] - inter
    return inter / np.maximum(ua, 1e-9)


def match(ref, test):
    """greedy by test confidence; returns list of (test_idx, ref_idx or -1, iou)"""
    res = []; used = set()
    if not len(test): return res
    M = iou_mat(test[:, :4], ref[:, :4]) if len(ref) else np.zeros((len(test), 0))
    for i in np.argsort(-test[:, 4], kind="stable"):
        best, bi = 0.0, -1
        for j in range(M.shape[1]):
            if j in used or int(ref[j, 5]) != int(test[i, 5]): continue
            if M[i, j] >= 0.5 and M[i, j] > best: best, bi = M[i, j], j
        if bi >= 0: used.add(bi)
        res.append((i, bi, best))
    return res


def ap50(all_ref, all_test):
    aps = []
    for cls in sorted({int(c) for r in all_ref for c in r[:, 5]}):
        n_gt = sum(int((r[:, 5] == cls).sum()) for r in all_ref)
        preds = []
        for k, (ref, test) in enumerate(zip(all_ref, all_test)):
            rr = ref[ref[:, 5] == cls]; tt = test[test[:, 5] == cls]
            for i, j, _ in match(rr, tt): preds.append((tt[i, 4], j >= 0))
        preds.sort(key=lambda p: -p[0])
        tp = np.cumsum([p[1] for p in preds]); fp = np.cumsum([not p[1] for p in preds])
        rec = tp / max(n_gt, 1); prec = tp / np.maximum(tp + fp, 1e-9)
        ap = 0.0
        for t in np.linspace(0, 1, 101):
            p = prec[rec >= t]; ap += (p.max() if len(p) else 0.0) / 101
        aps.append(ap)
    return float(np.mean(aps)) if aps else float("nan")


def run_tflite(path, imgs):
    import tensorflow as tf
    Interpreter = tf.lite.Interpreter          # (ai_edge_litert is ~200x slower on the int8 models on x86 python)
    it = Interpreter(model_path=path, num_threads=4); it.allocate_tensors()
    i0 = it.get_input_details()[0]; o_all = it.get_output_details()
    outs = []; t0 = time.time()
    for im in imgs:
        x = im[None].astype(np.float32) / 255.0
        if i0["dtype"] != np.float32:
            sc, zp = i0["quantization"]; x = np.clip(np.round(x / sc + zp), np.iinfo(i0["dtype"]).min, np.iinfo(i0["dtype"]).max).astype(i0["dtype"])
        it.set_tensor(i0["index"], x); it.invoke()
        ys = []
        for o0 in o_all:
            y = it.get_tensor(o0["index"])
            if o0["dtype"] != np.float32:
                sc, zp = o0["quantization"]; y = (y.astype(np.float32) - zp) * sc
            ys.append(y)
        outs.append(ys)
    return outs, dict(in_dtype=str(np.dtype(i0["dtype"])), out_dtype=[str(np.dtype(o["dtype"])) for o in o_all], in_shape=[int(v) for v in i0["shape"]], out_shape=[[int(v) for v in o["shape"]] for o in o_all], py_ms_per_img=round((time.time() - t0) / len(imgs) * 1000, 1))


def decode_any(ys, conf):
    """1 output = std head; 2 outputs = split head (box_dist has 64 channels, cls_logits 80)"""
    if len(ys) == 1: return D.decode(ys[0], conf=conf)
    a, b = ys
    ca = a.shape[1] if a.shape[1] in (64, 80) else a.shape[-1]
    return D.decode_split(a, b, conf=conf) if ca == 64 else D.decode_split(b, a, conf=conf)


def main():
    imgs = np.load(os.path.join(DATA, "parity_views.npy")); n = len(imgs)
    import torch
    from ultralytics import YOLO
    model = YOLO(PT).model.float().eval()
    ref_heads = []
    with torch.no_grad():
        for im in imgs:
            x = torch.from_numpy(im[None].astype(np.float32) / 255).permute(0, 3, 1, 2)
            ref_heads.append(model(x)[0].numpy())
    results = {}
    ops = {"day_0.35": 0.35, "night_0.55": 0.55}
    ref = {k: [D.decode(h, conf=c) for h in ref_heads] for k, c in ops.items()}
    gt_low = ref["day_0.35"]
    print("reference .pt detections @0.35:", sum(len(r) for r in gt_low), "boxes in", n, "images;  @0.55:", sum(len(r) for r in ref["night_0.55"]))
    only = sys.argv[1:]
    for path in sorted(glob.glob(os.path.join(MODELS, "*.tflite"))):
        if only and not any(o in path for o in only): continue
        name = os.path.basename(path)
        try:
            print("running", name, flush=True); heads, info = run_tflite(path, imgs); print("  inference done", info, flush=True)
        except Exception as e:
            results[name] = dict(error=str(e)); print(name, "FAILED", e); continue
        r = dict(info=info, size_mb=round(os.path.getsize(path) / 2 ** 20, 2))
        for k, c in ops.items():
            test = [decode_any(h, c) for h in heads]
            tp = sum(sum(1 for _, j, _ in match(rf, ts) if j >= 0) for rf, ts in zip(ref[k], test))
            nt, nr = sum(len(t) for t in test), sum(len(x) for x in ref[k])
            ious = [iu for rf, ts in zip(ref[k], test) for _, j, iu in match(rf, ts) if j >= 0]
            r[k] = dict(ref_boxes=nr, test_boxes=nt, recall=round(tp / max(nr, 1), 4), precision=round(tp / max(nt, 1), 4), mean_iou=round(float(np.mean(ious)) if ious else 0, 4))
        low = [decode_any(h, 0.05) for h in heads]
        r["AP50_vs_pt@0.35"] = round(ap50(gt_low, low), 4)
        # raw head agreement: score of the best class per anchor
        d = []
        for a, b in zip(ref_heads, heads):
            if len(b) != 1: continue
            A = D.head_to_anchors(a); B = D.head_to_anchors(b[0])
            if A.shape == B.shape: d.append(np.abs(A[:, 4:].max(1) - B[:, 4:].max(1)).mean())
        r["mean_abs_score_diff"] = round(float(np.mean(d)), 5) if d else None
        results[name] = r
        print(name, json.dumps(r))
    json.dump(dict(n_images=n, reference=PT, models=results), open(os.path.join(REPO, "tools", "realityview", "live", "fixtures", "parity.json"), "w"), indent=1)


if __name__ == "__main__":
    main()
