"""
Export the calibration constants + verify our numpy remap tables against the REAL rv_geom.GeomStage grids (CPU, depth model stubbed).
run with the existing venv:  _build/ai-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/gen_calibration.py
writes tools/realityview/live/fixtures/rv_live_calib.json
"""
import os, sys, types
import numpy as np
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rvlive_ref as R
import torch


def real_geomstage(rv3):
    """rv_geom.GeomStage on CPU without loading the depth network"""
    import transformers
    class _Stub(torch.nn.Module):
        pass
    transformers.AutoModelForDepthEstimation.from_pretrained = classmethod(lambda cls, *a, **k: _Stub())
    from rv3 import rv_geom
    return rv_geom.GeomStage("cpu")


def main():
    rv3 = R.load_rv3()
    out = os.path.join(R.RV, "live", "fixtures", "rv_live_calib.json")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    cal = R.export_calibration(rv3, out)
    print("wrote", out)
    G = real_geomstage(rv3)
    grid = G.grid.numpy()                                             # (4,VH,VW,2) in [-1,1], align_corners=True
    W, H = cal["cell"]["w"], cal["cell"]["h"]
    worst = 0.0
    for i, cam in enumerate(R.CAMS):
        u, v = R.view_uv(cal, cam)
        gu, gv = (grid[i, ..., 0] + 1) / 2 * (W - 1), (grid[i, ..., 1] + 1) / 2 * (H - 1)
        d = max(np.abs(u - gu).max(), np.abs(v - gv).max()); worst = max(worst, d)
        gd = np.abs(R.GroundGeom(cal).dirs[i] - G.dirs[i].numpy()).max()
        print(f"{cam}: max |uv(numpy f64) - GeomStage grid| = {d:.5f} px, max dir diff {gd:.2e}")
    print("WORST", worst)
    assert worst < 0.05


if __name__ == "__main__":
    main()
