"""พิมพ์ rv3_metrics.json แบบย่อ  ใช้: python r2/rv3_show.py [ชื่อ ...]"""
import json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
d = json.load(open(os.path.join(C.OUT, "rv3", "rv3_metrics.json"))); ks = ("recall", "models_per_frame", "phantom_per_frame", "phantom2_per_frame", "id_switch_per_100", "pos_err_median_m", "range_bias_m", "ms", "yolo_ms")
print("name grp " + " ".join(ks) + " | common: n pos/base bias/base | links idsw/base")
for n in (sys.argv[1:] or d):
    for g in ("_night", "_day"):
        a = d[n][g]; c = a.get("common", {})
        print(n, g, " ".join(str(a.get(k)) for k in ks), "|", c.get("n"), f"{c.get('pos_err_median_m')}/{c.get('base_pos_err_median_m')}", f"{c.get('range_bias_m')}/{c.get('base_range_bias_m')}", "|", c.get("id_links"), f"{c.get('id_switch_per_100')}/{c.get('base_id_switch_per_100')}")
