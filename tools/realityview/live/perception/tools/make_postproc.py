"""Tiny TFLite "post-processing" models for the live perception app.

Why: the head unit runs Java interpreted (Dalvik JIT off), so scanning the YOLO head (80 x 5040 class scores) in Java costs
~100 ms per frame. These models do the reduction natively (TFLite CPU kernels, < 1 ms); Java then only looks at the
anchors whose best class score passes the threshold (Detector.decode(..., cand) / decodeSplit(..., cand)).

  post_std.tflite   in  [1,84,5040] (std head: xywh + 80 class probs)  -> out0 [1,5040] max class prob, out1 [1] max box value
  post_split.tflite in  [1,80,5040] (split head class logits)          -> out0 [1,5040] max class logit

run:  _build/tfl-venv/Scripts/python.exe -X utf8 tools/realityview/live/perception/tools/make_postproc.py
writes tools/realityview/live/perception/app/src/main/assets/post_{std,split}.tflite and self-checks them with tf.lite.Interpreter.
"""
import os
import numpy as np
import tensorflow as tf

N = 5040
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets")


def convert(fn):
    conv = tf.lite.TFLiteConverter.from_concrete_functions([fn.get_concrete_function()], fn)
    conv.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    return conv.convert()


@tf.function(input_signature=[tf.TensorSpec([1, 84, N], tf.float32, name="head")])
def post_std(head):
    cls_max = tf.reduce_max(head[:, 4:, :], axis=1)          # [1, N]
    box_max = tf.reshape(tf.reduce_max(head[:, :4, :]), [1])  # [1]
    return cls_max, box_max


@tf.function(input_signature=[tf.TensorSpec([1, 80, N], tf.float32, name="cls_logits")])
def post_split(logits):
    return tf.reduce_max(logits, axis=1)


def check(path, shape):
    it = tf.lite.Interpreter(model_path=path)
    it.allocate_tensors()
    x = np.random.default_rng(1).standard_normal(shape).astype(np.float32)
    it.set_tensor(it.get_input_details()[0]["index"], x)
    it.invoke()
    outs = {tuple(d["shape"]): it.get_tensor(d["index"]) for d in it.get_output_details()}
    if shape[1] == 84:
        assert np.array_equal(outs[(1, N)], x[:, 4:, :].max(axis=1))
        assert np.array_equal(outs[(1,)], np.array([x[:, :4, :].max()], np.float32))
    else:
        assert np.array_equal(outs[(1, N)], x.max(axis=1))
    print("  ok", os.path.basename(path), os.path.getsize(path), "bytes", [tuple(d["shape"]) for d in it.get_output_details()])


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    for name, fn, shape in (("post_std.tflite", post_std, (1, 84, N)), ("post_split.tflite", post_split, (1, 80, N))):
        p = os.path.join(OUT, name)
        with open(p, "wb") as f:
            f.write(convert(fn))
        check(p, shape)
