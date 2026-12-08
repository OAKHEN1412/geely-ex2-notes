"""split-head decoder fixture (CPU only): raw DFL logits + class logits of the .pt on one view -> expected boxes. run with the ai-venv python."""
import json, os, sys
import numpy as np, torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import decode_numpy as D
import rvlive_ref as R
from ultralytics import YOLO

FIX = os.path.join(R.RV, "live", "fixtures")
PT = os.path.join(R.REPO, "_build", "models", "ex2_finetune_r2", "yolo11s_ex2_r2b.pt")
pv = np.load(os.path.join(R.REPO, "_build", "live_data", "parity_views.npy"))
model = YOLO(PT).model.float().eval(); det = model.model[-1]
cap = {}
orig = det.forward_head
def spy(x, *a, **k):
    p = orig(x, *a, **k); cap["p"] = p; return p
det.forward_head = spy
out = []
for k in (1, 3):
    x = torch.from_numpy(pv[k:k + 1].astype(np.float32) / 255).permute(0, 3, 1, 2)
    with torch.no_grad(): head = model(x)[0].numpy()
    bd, cl = cap["p"]["boxes"].numpy(), cap["p"]["scores"].numpy()
    for conf, agn in ((0.35, True), (0.25, False), (0.55, True)):
        a = D.decode(head, conf=conf, agnostic=agn); b = D.decode_split(bd, cl, conf=conf, agnostic=agn)
        assert len(a) == len(b), (k, conf, len(a), len(b))
        if len(a): print(k, conf, agn, len(a), "max |std - split| box px:", float(np.abs(a[:, :4] - b[:, :4]).max()), "conf:", float(np.abs(a[:, 4] - b[:, 4]).max()))
        out.append(dict(view=k, conf=conf, agnostic=agn, dets=[[float(v) for v in r] for r in b]))
    if k == 1:
        bd.astype("<f4").tofile(os.path.join(FIX, "split_box_dist.bin")); cl.astype("<f4").tofile(os.path.join(FIX, "split_cls_logits.bin"))
json.dump(dict(cases=[c for c in out if c["view"] == 1]), open(os.path.join(FIX, "decoder_split_case.json"), "w"))
print("ok")
