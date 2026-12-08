"""
.pt -> TFLite for the rv3 view input (HxW = 384x640: the 640x380 view letterboxed to a multiple of 32).
run in the dedicated venv (torch-cpu + ultralytics + tensorflow + onnx2tf; NOT the ai-venv):
    _build/tfl-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/export_tflite.py [--skip-int8]

produces in _build/live_models/ (git-ignored):
  yolo11s_r2b_384x640_fp32.tflite        "std" head: one output [1, 84, 5040] = xywh (input pixels) + 80 class probabilities   -> decode_numpy.decode / Detector.decode
  yolo11s_r2b_384x640_fp16.tflite        same, fp16 weights
  yolo11s_r2b_384x640_split_fp32.tflite  "split" head: outputs box_dist [1,64,5040] (DFL logits, 4 sides x 16 bins) + cls_logits [1,80,5040]  (no decode ops in the graph)
  yolo11s_r2b_384x640_split_fp16.tflite
  yolo11s_r2b_384x640_int8_split.tflite  full-int8 weights+activations, float32 input/outputs (calibrated on 200 views)
  yolo11s_r2b_384x640_int8io_split.tflite  same but int8 input/outputs (no float<->int8 converts at the ends)
Why a split head for int8: the std head concatenates pixel-scale boxes (0..640) with probabilities (0..1) in ONE tensor -> one int8 scale -> scores destroyed.
decode: decode_numpy.decode_split (numpy) / Detector.decodeSplit (Java): candidates by class logit first, DFL softmax + anchor decode only for the survivors.
"""
import glob, os, shutil, sys, types
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
PT = os.path.join(REPO, "_build", "models", "ex2_finetune_r2", "yolo11s_ex2_r2b.pt")
OUT = os.path.join(REPO, "_build", "live_models")
WORK = os.path.join(OUT, "work")
CALIB = os.path.join(REPO, "_build", "live_data", "calib_views.npy")
H, W = 384, 640
STEM = "yolo11s_r2b_384x640"


def patch_onnx():
    import onnx.helper
    if not hasattr(onnx.helper, "float32_to_bfloat16"):
        import struct
        onnx.helper.float32_to_bfloat16 = lambda f: struct.unpack("=I", struct.pack("=f", f))[0] >> 16


def export_onnx_std(pt_copy):
    from ultralytics import YOLO
    m = YOLO(pt_copy)
    f = m.export(format="onnx", imgsz=(H, W), batch=1, simplify=True, opset=17, half=False, dynamic=False, device="cpu")
    return str(f)


def export_onnx_split(pt_copy, out):
    import torch
    from ultralytics import YOLO
    model = YOLO(pt_copy).model.float().eval().fuse()
    det = model.model[-1]
    det.export = True

    def fwd(x):
        p = det.forward_head(x, **det.one2many)
        return p["boxes"], p["scores"]
    det.forward = fwd
    x = torch.zeros(1, 3, H, W)
    with torch.no_grad():
        model(x)
        torch.onnx.export(model, x, out, input_names=["images"], output_names=["box_dist", "cls_logits"], opset_version=17, dynamo=False)
    import onnxslim, onnx
    onnx.save(onnxslim.slim(onnx.load(out)), out)
    return out


def onnx2tf_convert(onnx_file, out_dir, quant):
    # tf_converter backend: classic SavedModel -> TFLiteConverter path. (The default "flatbuffer_direct" backend segfaults on int8 calibration with TF 2.22 and writes fp16 convs as FLOAT16 tensors the TFLite 2.16 kernels reject.)
    patch_onnx()
    import onnx2tf
    kw = {}
    if quant:
        tmp = os.path.join(out_dir, "calib_uint8.npy"); os.makedirs(out_dir, exist_ok=True)
        np.save(tmp, np.load(CALIB))                                       # (200,384,640,3) uint8 RGB 0..255
        kw = dict(output_integer_quantized_tflite=True, custom_input_op_name_np_data_path=[["images", tmp, [[[[0, 0, 0]]]], [[[[255, 255, 255]]]]]])
    onnx2tf.convert(input_onnx_file_path=onnx_file, output_folder_path=out_dir, tflite_backend="tf_converter", not_use_onnxsim=True, verbosity="error", output_signaturedefs=True, **kw)
    if quant: os.remove(tmp)


def grab(out_dir, pat, dst, exclude=None):
    f = [x for x in glob.glob(os.path.join(out_dir, pat)) if not exclude or exclude not in os.path.basename(x)]
    assert f, (out_dir, pat, os.listdir(out_dir))
    shutil.copy(f[0], os.path.join(OUT, dst)); print("->", dst, round(os.path.getsize(f[0]) / 2 ** 20, 2), "MB")


def main():
    os.makedirs(WORK, exist_ok=True)
    pt_copy = os.path.join(WORK, "yolo11s_ex2_r2b.pt"); shutil.copy(PT, pt_copy)
    only = sys.argv[sys.argv.index("--only") + 1] if "--only" in sys.argv else None
    if only in (None, "std"):
        onnx_std = export_onnx_std(pt_copy)
        d_std = os.path.join(WORK, "std"); shutil.rmtree(d_std, ignore_errors=True); onnx2tf_convert(onnx_std, d_std, quant=False)
        grab(d_std, "*_float32.tflite", f"{STEM}_fp32.tflite"); grab(d_std, "*_float16.tflite", f"{STEM}_fp16.tflite")
        if only == "std": return
    onnx_split = export_onnx_split(pt_copy, os.path.join(WORK, "yolo11s_split.onnx"))
    if "--skip-int8" in sys.argv:
        d_sp = os.path.join(WORK, "split"); onnx2tf_convert(onnx_split, d_sp, quant=False)
        grab(d_sp, "*_float32.tflite", f"{STEM}_split_fp32.tflite"); grab(d_sp, "*_float16.tflite", f"{STEM}_split_fp16.tflite"); return
    d_sp = os.path.join(WORK, "split"); onnx2tf_convert(onnx_split, d_sp, quant=True)
    grab(d_sp, "*_float32.tflite", f"{STEM}_split_fp32.tflite"); grab(d_sp, "*_float16.tflite", f"{STEM}_split_fp16.tflite")
    grab(d_sp, "*_integer_quant.tflite", f"{STEM}_int8_split.tflite", exclude="full_integer")
    grab(d_sp, "*_full_integer_quant.tflite", f"{STEM}_int8io_split.tflite")


if __name__ == "__main__":
    main()
