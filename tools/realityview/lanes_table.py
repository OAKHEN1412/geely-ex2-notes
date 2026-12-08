import json, os, sys
R = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "_drive", "lanes_eval", "results.json")
r = json.load(open(R))
for m, v in r.items():
    d = v["summary"]
    print(m, {k: (d[k]["recall"], d[k]["recall_30cm"], d[k]["mean_err_px"], d[k]["mean_err_m"], d[k]["false_lines_per_frame"], d[k]["frames_with_false"], f'{d[k]["noGT_frames_with_det"]}/{d[k]["noGT_frames"]}') for k in ("day", "night")}, d["ms_mean"])
