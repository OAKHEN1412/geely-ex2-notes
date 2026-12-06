import glob, json, os, sys
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import ft_common as C
for p in sorted(glob.glob(os.path.join(C.OUT, "pseudo", "*.json"))):
    clip = os.path.basename(p)[:-5]; tp = os.path.join(C.OUT, "teacher_view", clip + ".json")
    need = [s for s in json.load(open(p)) if (lambda f, sp: sp == "val" or (sp == "train" and (f // C.STRIDE) % C.sub_of(clip) == 0))(C.parse_stem(s)[1], C.split_of(clip, C.parse_stem(s)[1]))]
    have = set(json.load(open(tp))) if os.path.exists(tp) else None
    print(clip, "need", len(need), "have", None if have is None else len(have), "missing", None if have is None else len([s for s in need if s not in have]))
