# Reality View LIVE kit (feasibility): run the car-detection pipeline on the Geely EX2 head unit

Goal: later draw the detected vehicles in 3D inside our navigation map. This folder is the **feasibility kit only**:
model export, an Android benchmark APK, and a plain-Java port of the geometry/tracker with fixtures that prove it matches the Python (`rv_gen3/rv3.py`).

Nothing here is committed. Models / images / big fixtures are git-ignored (`live/.gitignore`); venvs and models live in `_build/` (already ignored).

```
live/
  export/                 Python (export, numpy reference, fixture + parity generators)
    rvlive_ref.py           numpy "golden" reference: raw YUYV -> view -> YOLO input, box -> ego. Cross-checked against the REAL rv3 code
    decode_numpy.py         YOLO head decoder + NMS in numpy (mirrors ultralytics NMS) - "std" head and "split" head (int8)
    gen_calibration.py      writes fixtures/rv_live_calib.json (+ verifies our tables vs the real rv_geom.GeomStage grids)
    make_views.py           generates 200 calibration + 50 parity view images with rv3's real view code from the clips in _drive/
    export_tflite.py        .pt -> ONNX -> onnx2tf -> TFLite fp32 / fp16 / int8   (venv: _build/tfl-venv)
    parity.py               exported models vs the .pt on 50 held-out views
    make_fixtures.py        dumps inputs/outputs of the real rv3 pipeline as Java test fixtures (GPU, ~1 min)
    make_split_fixture.py   same for the split-head decoder (CPU)
  bench/                  Android app com.oakhen.perfbench (Gradle) - TFLite latency on CPU 1/2/4 thr, GPU delegate, NNAPI, + GLES info + Java geometry timing
  geom-java/              plain Java 17 + JUnit5 (Gradle): RemapTable (raw YUYV -> views), ImageOps, Detector (decode+NMS), Ego (box -> ego metres), KTracker, MiniJson
  fixtures/               rv_live_calib.json (calibration the app loads), ego_cases.json, tracker_cases.json, decoder*_case.json, parity.json, summary.json  (+ big *.bin, ignored)
```

## What the pipeline is (and the one thing that changed)
rv3 feeds YOLO a **view**: per camera an equirect image 448x266 (az +-85 deg, el +30..-70) sampled from the 768x480 dashcam cell with the calibrated fisheye model
(`_drive/rv_eval3/calib3.json` applied on `rv_gen/geom.py`), BGR, resized to **640x380** (cv2 INTER_LINEAR). ultralytics letterboxes that to **384x640 (HxW)** (pad 114, 2 rows top/bottom) = the model input size used here.
On the car the app gets the raw 5120x800 YUYV frame (4 x 1280x800). The dashcam cell *is* `CarCamGl`'s nearest-neighbour 0.6x of that raw frame, so `RemapTable` composes both lookups:
view pixel -> 4 bilinear taps -> raw YUYV pixels (BT.601 limited decode, 8-bit rounding exactly like the GPU shader). The only domain difference vs the Python run is that the H.264 compression of the dashcam clips is absent.

Not ported: the SegFormer-based filters of rv3 (`gndf/segf` check, ground/free-space/lane rendering). The box -> ego conversion and tracker do not depend on them (run3 only drops boxes the segmenter calls "ground"; without it you may keep a few extra false positives).

## 1. Model export
Models in `_build/live_models/` (size from this run). Input NHWC 1x384x640x3 RGB, values 0..1 (float models) - letterbox/resize exactly as `ImageOps.toYoloInput`.

| file | head | precision | MB |
|---|---|---|---|
| `yolo11s_r2b_384x640_fp32.tflite` | std | fp32 | 36.2 |
| `yolo11s_r2b_384x640_fp16.tflite` | std | fp16 weights | 18.2 |
| `yolo11s_r2b_384x640_split_fp32.tflite` | split | fp32 | 36.1 |
| `yolo11s_r2b_384x640_split_fp16.tflite` | split | fp16 weights | 18.1 |
| `yolo11s_r2b_384x640_int8_split.tflite` | split | full int8 (weights+activations), float32 in/out | 9.5 |
| `yolo11s_r2b_384x640_int8io_split.tflite` | split | full int8, int8 in/out (scale/zero-point read from the tensor) | 9.5 |

*std head*: one output `[1,84,5040]` = xywh in input pixels + 80 class probabilities -> `decode_numpy.decode` / `Detector.decode`.
*split head*: two outputs `box_dist [1,64,5040]` (DFL logits, 4 sides x 16 bins) and `cls_logits [1,80,5040]`, no decode ops in the graph -> `decode_numpy.decode_split` / `Detector.decodeSplit`
(boxes + scores in one int8 tensor would share one quantisation scale and destroy the scores; with the split head each tensor is quantised separately and the 16-bin DFL softmax is robust to int8 noise).
Decode picks candidates on the class logit first; DFL + anchor math only runs for the few survivors (cheap in interpreted Java).

* yolo11n: **not exported** - no fine-tuned 11n exists (only stock `_drive/bench/yolo11n.pt`); not trained, as instructed.
* Calibration: 200 views (100 night 2026-12-02, 100 day 2026-12-03, even-indexed clips) from rv3's real view code.  Parity set: 50 views from the odd-indexed clips (disjoint).
* Quirks found (also why export_tflite.py looks the way it does): onnx2tf 2.6.9 default `flatbuffer_direct` backend segfaults on int8 calibration with TF 2.22 and writes fp16 tensors that TFLite 2.16 kernels reject -> `tflite_backend="tf_converter"` is used. Ultralytics 8.4.228 `format=tflite/litert` is Linux-only, so we call onnx2tf ourselves. The int8 conversion takes ~20 min on the laptop (onnx2tf also builds int16-activation variants we do not use).

```
py -m venv _build/tfl-venv
_build/tfl-venv/Scripts/python.exe -m pip install tensorflow-cpu
_build/tfl-venv/Scripts/python.exe -m pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
_build/tfl-venv/Scripts/python.exe -m pip install ultralytics onnx onnxslim onnxruntime onnx2tf tf_keras sng4onnx onnx-graphsurgeon psutil ai-edge-litert
_build/ai-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/gen_calibration.py     # constants + table check
_build/ai-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/make_views.py          # calib/parity views (uses clips in _drive/)
_build/tfl-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/export_tflite.py      # ~25 min, writes _build/live_models/*.tflite
_build/tfl-venv/Scripts/python.exe -X utf8 tools/realityview/live/export/parity.py             # -> fixtures/parity.json
```

### Parity (50 held-out views, same numpy decoder on both sides, reference = `.pt` at conf 0.35 (123 boxes) / 0.55 (83 boxes), agnostic NMS iou 0.7)
| model | day@0.35 recall / precision / mean IoU | night@0.55 recall / precision / mean IoU | AP50 vs .pt |
|---|---|---|---|
| fp32 (std and split) | 1.000 / 1.000 / 1.0000 | 1.000 / 1.000 / 1.0000 | 1.000 |
| fp16 (std and split) | 1.000 / 1.000 / 0.9997 | 1.000 / 1.000 / 0.9998 | 1.000 |
| int8 (float io) = int8io | 0.911 / 0.966 / 0.950 | 0.892 / 0.902 / 0.961 | 0.970 |

fp32/fp16 are numerically the .pt (box IoU >= 0.9997). **int8 is not free**: at the operating points it drops ~9-11 % of the reference boxes (116 of 123 kept at 0.35, 82 of 83 boxes but only 0.90 precision at 0.55: the scores near the threshold move). AP50 0.97.
Possible fixes if int8 is needed on the car: lower the thresholds ~0.05, calibrate on more/rarer-class images, or quantisation-aware fine-tuning (not done - no training allowed here).
Numbers are in `fixtures/parity.json`; the python runs use `tf.lite.Interpreter` (ai_edge_litert is ~25 s/image on the int8 models on x86 python).

## 2. Benchmark app (`bench/`)
Build: `cd bench && set JAVA_HOME=C:\Users\Pishe\AppData\Local\Programs\Microsoft\jdk-17.0.10.7-hotspot && gradlew assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk` (7.6 MB; arm64-v8a, armeabi-v7a, x86_64; minSdk 28, targetSdk 28; TFLite 2.16.1 from Maven Central, no Google services).
Before building copy a sample view to `bench/app/src/main/assets/sample_view.png` (`_build/live_data/sample_view.png`, made by make_views.py; git-ignored).

Device run (see the exact commands in the report / below). Extras: `--es models all|substr,substr` `--ei runs 30` `--ei warmup 5` `--es modes cpu1,cpu2,cpu4,cpu8,gpu,nnapi` `--es dir <model dir>` `--es info only` `--ez java false`.
Output: logcat tag `PerfBench`, `/sdcard/Download/perfbench.txt` (if the permission is granted), `/sdcard/Android/data/com.oakhen.perfbench/files/perfbench.txt`, and `/data/data/com.oakhen.perfbench/files/perfbench.txt`; the DONE line prints the paths.
Per (model, mode) it prints `init_ms` (interpreter + delegate build), `first_ms` (first inference, includes GPU shader compile), median/p90/min/mean, input/output shape, and a sanity value (`anchors>0.35`, `top`) so a delegate returning garbage is noticed.
It also logs: ABI lists, 64-bit-ness of the process, core count/cpuinfo, `reqGlEsVersion`, and an offscreen EGL context probe (ES3 via the ES3 bit, then ES2 bit + client version 3, then ES2): `GL_VERSION`, `GL_RENDERER`, extensions count, max texture size (MapLibre needs ES 3.0).
A last block times the **plain Java** pieces on the device (table build, raw -> 4 views, resize+letterbox, head decode, box -> ego, tracker). The head unit reportedly runs with the Dalvik JIT disabled, so interpreted speed is the thing to measure there.

## 3. Java port (`geom-java/`)
`cd geom-java && gradlew test` (JDK 17). Fixtures come from `export/make_fixtures.py` + `make_split_fixture.py`; the tests skip (not fail) if a big `.bin` fixture is missing.

| test | what is compared | tolerance asked | result |
|---|---|---|---|
| `RemapTableTest` | tap table (4 raw-pixel offsets + weights per view pixel, 4 cams x 448x266) vs numpy reference | bit-exact or 0.5 px | **0 of 1,906,688 offsets differ, weights within 2.3e-10 px** (numpy ref vs real `GeomStage` grids: 1e-4 px) |
| `RawPipelineTest` | raw 5120x800 YUYV -> 4 views, then cv2-style resize + letterbox -> model input | (not specified) | views **bit-exact** (0 of 1,430,016 bytes differ); resize/letterbox vs real cv2: max 1 gray level |
| `EgoTest` | box -> ego (x, y) vs real `rv3.detections()`: 25 cases (204 objects, real + synthetic edge cases) | 1 cm | worst **1.9e-6 m** (float32 in the Python tables) |
| `KTrackerTest` | full tracker state (s, P, hits, miss, age, alpha, cross, hd, votes, ids, visible set) every frame, 2 clips x 70 frames, 1416 track-states | 1e-6 | worst **7e-15** |
| `DetectorTest` | head decode + NMS: std head and split head vs numpy decoder (which matches `ultralytics.predict` to 8e-6 px) | - | 0 diff (13 boxes in 3 NMS settings) |

Fixtures come from the REAL code: tracker + ego cases are produced by `rv3.detections()` / `rv3.KTracker` (real YOLO on the GPU) on 2 clips x 70 consecutive frames (night 2026-12-02 18:09, day 2026-12-03 14:41) plus synthetic edge cases (horizon, bottom-clipped, overlapping the ego car, duplicates across cameras).
The raw-frame fixture is synthesised from a real dashcam frame (we have no real raw YUYV dump here): numpy reference `raw_to_views` vs rv3's own `GeomStage.views` on the same cells: mean abs diff 0.64 / p99 2 gray levels, same detections on all 4 cameras. Java == numpy reference bit-exact.

API sketch (all in `com.oakhen.rv`):
```java
Calib c = Calib.parse(json);                  // fixtures/rv_live_calib.json, ship as an asset
RemapTable rt = new RemapTable(c);             // ~0.1 s on a PC JVM, ~1 s on the emulator; or precompute offline
rt.render(rawYuyv, camIdx, viewBgr);           // 448x266x3 BGR
ImageOps.toYoloInput(c, viewBgr, rgb384x640);  // -> model input (uint8 RGB, /255 for float models)
List<Detector.Det> d = Detector.decode(head, 5040, 84, true, conf, c.nmsIou, KEEP, true, c.maxDet, c);   // or decodeSplit(...)
Ego ego = new Ego(c); objs = ego.merge(concat(ego.boxesToObjs(cam, boxes)...)); // ego metres (x right, y forward)
KTracker trk = new KTracker(c); trk.update(dets);  // one call per camera frame (~5 fps)
```

## 4. Live service (`perception/`, app `com.oakhen.perception`)
```
OAKHEN (system app)                         com.oakhen.perception (normal app, debug key)                     navapp com.oakhen.nav
 CarCam 5120x800 YUYV ~5 fps                 PerceptionService (foreground, BOOT_COMPLETED, launcher activity)
 LiveTap 127.0.0.1:47810  --front 1280x800-->  GlRemap (EGL pbuffer, GLSL ES 1.00): YUYV -> view -> 640x384 float tensor
   auth: peer uid (/proc/net/tcp*)           TFLite: GPU delegate (fp16 std head) | CPU fallback (int8 split head)
   or /sdcard/EX2DASH/live.key                post_*.tflite reduce class scores natively -> Detector.decode(idx) -> Ego -> KTracker
   header: gear/speed/pdc, R = no image      NDJSON ------------------------------------------------------>  LiveObjectFeed 127.0.0.1:47820
 WebDash /api/ai/status, /api/ai/live.mjpg <-- HTTP 127.0.0.1:47811: /status /live.mjpg /snap.jpg /
   (token, :8088 Wi-Fi / :8089 Tailscale), dash.html card "ภาพ AI สด"
```
* **No per-pixel Java** (the car runs Java interpreted): the remap/letterbox is 2 shader passes; the tensor pass writes the float32 bytes of k/255 through a 256-texel LUT,
  so `glReadPixels` fills the TFLite input buffer directly. Class-score scanning (80 x 5040) is done by two tiny TFLite models (`tools/make_postproc.py`,
  2 KB, in assets); Java decodes only the candidate anchors (`Detector.decode(..., idx, n, normalised)`, equivalence test in `DetectorTest`).
* GPU remap vs the Java reference on `fixtures/raw_frame.yuyv` (front cam, emulator SwiftShader ES2): **view 0 of 357,504 bytes differ, tensor 0 of 737,280 values differ (max 0)**,
  every float bit-exact k/255; vs the cv2 fixture max 1 level (same as the Java port). JVM proofs: `RemapCoordsTest` (tables == RemapTable for all 1,906,688 taps; the shader's
  exact fp32 integer decomposition == ImageOps.resizeLinear bit for bit), `ProtocolTest` (tap header + NDJSON). Self-test on a device:
  `am start-foreground-service -n com.oakhen.perception/.PerceptionService --es selftest /data/local/tmp/perception/raw_frame.yuyv` -> logcat `PerceptionSelfTest`.
* Pauses (no GPU/TFLite work): gear R (OAKHEN sends headers only; navapp still gets `objs:[]` + gear/pdc), camera off / no frame, screen off (tap connection closed so
  CarCam idles out after 20 s). <= 4 fps, background thread priority, CPU fallback uses 2 threads.
* A native crash of the GPU delegate leaves `files/gpu_attempt`; the next start goes straight to the CPU model (`--ez retry_gpu true` forgets it).
* NDJSON: `{"t","objs":[{"id","cls","x","y","h"}],"pdc":{"front","rear"},"gear","speed"}` (h = degrees clockwise from ego heading, from the tracker heading).

Build / test / deploy (never against the car without the owner):
```
cd tools/realityview/live/perception && set JAVA_HOME=...jdk-17... && gradlew assembleDebug testDebugUnitTest
bash tools/realityview/live/perception/deploy_live.sh <adb-serial>      # APK + fp16 (GPU) + int8_split (CPU) models -> app files dir, start, print /status after 20 s
# offline e2e on an emulator: py perception/tools/fake_tap.py --raw fixtures/raw_frame.yuyv --gears 8:20,2:12,8:3600 ; py perception/tools/ndjson_listen.py
#   adb -s emulator-5590 reverse tcp:47810 tcp:47810 ; adb -s emulator-5590 reverse tcp:47820 tcp:47820
```
Watch: phone -> OAKHEN web page (pair PIN) -> card "ภาพ AI สด" -> ดูสด, or on the PC `adb -s <serial> forward tcp:47811 tcp:47811` then http://127.0.0.1:47811/.
OAKHEN switch: pref `live_ai` (default on) in `ex2dev` prefs.

## Open risks
1. **Head unit has the Dalvik JIT off (`dalvik.vm.usejit=false`, docs/19)**: plain Java runs interpreted. On the emulator (JIT on) raw->4 views takes ~100 ms and the table build ~1 s; interpreted this can be 10-50x slower. The bench prints these on the car (`RESULT JAVA ...`). If too slow, do the remap on the GPU (GL shader like `CarCamGl`, the tap table as a texture) or in a small NDK library; head decode / ego / tracker are cheap (<2 ms) either way.
2. **Compute budget**: yolo11s at 384x640 is ~21.6 GFLOPs per camera; 4 cameras x 5 fps = ~430 GFLOP/s of detector work on an already loaded MediaTek SoC. Expect to need round-robin cameras (front/rear first), 2-3 fps per camera, or a nano model (none fine-tuned exists). **The tracker assumes one `update()` per frame of all cameras**: if cameras are processed alternately, tracks of the other cameras would be coasted/killed, so the tracker needs per-camera visibility gating before that is done.
3. **Delegates are unknown on the car**: NNAPI on Android 9 is 1.1 at best (no per-channel int8 conv, many ops fall back, the TFLite fp16 model is rejected by the delegate even in the emulator); the GPU delegate needs OpenCL or GLES 3.1 compute (`gpu` = TFLite's own choice, `gpugl` forces OpenGL, `gpucl` forces OpenCL; on the emulator `gpu` dies with an OpenCL symbol error and `gpugl` with an EGL config error). For delegates use the fp32 model; for CPU the int8 or fp32 one. XNNPACK threading on the SoC is untested: the emulator does not scale with threads, so only the car numbers count.
4. **GLES**: the probe tries ES 3.0 three ways; the emulator only gave ES2 (`OpenGL ES 2.0 (... 3.0 SwiftShader)`). MapLibre needs the car to report >= 3.0. Read the `GL_VERSION` / `GL_RENDERER` lines from the car.
5. **No real raw YUYV dump was available** here: the raw-frame fixture is synthesised from a dashcam frame (4:2:2 chroma sharing, 8-bit rounding): mean 0.64 / p99 2 gray levels from rv3's own views, same detections on all 4 cameras. The real raw frames have no H.264 artefacts, so a small domain shift is possible (expected in the model's favour, untested). Please capture one real `/data/hal_dump_camera.yuv` frame and run `RawPipelineTest`-style comparison against the dashcam clip of the same moment.
6. **Segmentation filters not ported** (SegFormer ground/vehicle masks): the Python run drops boxes the segmenter calls "ground"; the live pipeline will keep them -> a few extra ghosts. The tracker (N_CONF=3) removes most flicker.
7. int8 recall loss (above). Calibration set is 200 views; night/day thresholds (0.55/0.35) are not re-tuned for int8.
8. 32-bit userspace is still possible: the APK carries arm64-v8a, armeabi-v7a (and x86_64 for emulators); the app prints `SUPPORTED_ABIS`, `abis32/abis64` and `Process.is64Bit()`. If the process is 32-bit, a MapLibre build with 32-bit native libs is needed too.
9. `/data/local/tmp/perf` is read by the app via plain file access (works with targetSdk 28 on stock Android 9); if SELinux on the head unit refuses, the app also looks in `/sdcard/Android/data/com.oakhen.perfbench/files/perf`, `/sdcard/Download/perf`, `/sdcard/perf` (the log says which candidates were readable).
10. Git Bash on Windows rewrites `/data/...` arguments: use `MSYS_NO_PATHCONV=1` or PowerShell/cmd for the adb commands below. This laptop's C: was down to ~3 GB free during this work (other agents' AVD images in the temp dir); the venv `_build/tfl-venv` is ~3 GB and can be deleted once the models exist.
11. The int8 export takes ~20 minutes (onnx2tf also writes int16-activation variants we do not use); `export_tflite.py` only picks the four files we need at the end.
## Commands for the car (run by you; I did not touch it)
PowerShell (or add `MSYS_NO_PATHCONV=1` in Git Bash). `<car-adb-serial>` = the car's adb endpoint.
```
adb -s <car-adb-serial> install -r -g tools\realityview\live\bench\app\build\outputs\apk\debug\app-debug.apk
adb -s <car-adb-serial> shell mkdir -p /data/local/tmp/perf
adb -s <car-adb-serial> push _build\live_models\yolo11s_r2b_384x640_fp32.tflite   /data/local/tmp/perf/
adb -s <car-adb-serial> push _build\live_models\yolo11s_r2b_384x640_int8io_split.tflite /data/local/tmp/perf/
adb -s <car-adb-serial> push _build\live_models\yolo11s_r2b_384x640_fp16.tflite   /data/local/tmp/perf/      # optional
adb -s <car-adb-serial> shell am start -n com.oakhen.perfbench/.MainActivity --es info only                  # GLES + ABI only (2 s)
adb -s <car-adb-serial> shell am start -n com.oakhen.perfbench/.MainActivity --es models all --ei runs 30
adb -s <car-adb-serial> logcat -d -s PerfBench:I > perfbench_car.txt                                          # or wait for the DONE line and:
adb -s <car-adb-serial> pull /sdcard/Download/perfbench.txt .
```
Run it with the car parked and the usual apps running (Maps open) to see realistic numbers; NNAPI/GPU configs that are very slow stop after `--ei maxsec` (default 90 s) with fewer runs.
`--es models` accepts substrings, e.g. `--es models fp32,int8io`; `--es modes cpu4,gpu,gpugl,nnapi` limits the sweep (a native crash of one delegate kills the process: rerun with the remaining modes, the report file is written incrementally).

