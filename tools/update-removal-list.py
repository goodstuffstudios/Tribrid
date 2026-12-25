"""Turns the Universal Android Debloater list into manager/src/main/assets/removal.tsv.

Usage: python update-removal-list.py uad_lists.json ../manager/src/main/assets/removal.tsv
Source (GPL-3.0): github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation, resources/assets/uad_lists.json
"""
import json, re, sys

clean = lambda s: re.sub(r"[ \t]+", " ", (s or "").strip()).replace("\\", "/").replace("\r", "").replace("\n", "\\n")
data = json.load(open(sys.argv[1], encoding="utf8"))
with open(sys.argv[2], "w", encoding="utf8", newline="\n") as out:
    for pkg in sorted(data):
        a = data[pkg]
        assert re.fullmatch(r"[\w.\-]+", pkg) and a["removal"] in ("Recommended", "Advanced", "Expert", "Unsafe"), pkg
        out.write("\t".join((pkg, a["removal"], " ".join(a.get("neededBy") or []), clean(a.get("description")))) + "\n")
