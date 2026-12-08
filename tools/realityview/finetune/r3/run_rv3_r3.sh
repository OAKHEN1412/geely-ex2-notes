#!/bin/sh
# ใช้: sh r3/run_rv3_r3.sh <tag> <weights> [conf] [--agnostic-nms] [--iou 0.7]   -> _drive/ft_eval_r3/rv3  (กลางคืน 3 คลิป + กลางวัน 6 คลิป x 100 เฟรม)
cd /c/Users/Pishe/Desktop/geely-ex2-notes
N=_drive/20261202; D=_drive/20261203
_build/ai-venv/Scripts/python -X utf8 tools/realityview/rv_gen3/run3.py _drive/ft_eval_r3/rv3 _drive/rv_eval3/calib3.json \
  $N/cam_20261202_180712.mp4:60:100 $N/cam_20261202_180913.mp4:100:100 $N/cam_20261202_181914.mp4:50:100 \
  $D/cam_20261203_132156.mp4:100:100 $D/cam_20261203_132456.mp4:100:100 $D/cam_20261203_132556.mp4:100:100 $D/cam_20261203_144124.mp4:100:100 $D/cam_20261203_144224.mp4:100:100 $D/cam_20261203_144625.mp4:100:100 \
  --yolo $2 --conf ${3:-0.35} --tag _$1 $4 $5 $6 2>&1 | grep -E '^\d|^[0-9]{6} |Error|error|Traceback' | cut -c1-400
