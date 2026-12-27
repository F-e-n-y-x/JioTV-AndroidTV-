"""Build JTV's text fonts from Google Sans (OFL, Google Fonts): one static file per weight, subset to
Latin, punctuation and the Hindi letters.

Usage: uv run --with fonttools python build_google_sans.py <dir with G400.ttf G500.ttf G600.ttf G700.ttf> <out dir>
"""
import os
import sys

from fontTools import subset
from fontTools.ttLib import TTFont

src, out = sys.argv[1], sys.argv[2]
UNICODES = (list(range(0x20, 0x7F)) + list(range(0xA0, 0x180)) + list(range(0x2010, 0x2028)) + [0x2030, 0x2032, 0x2033, 0x2039, 0x203A, 0x20B9, 0x20AC, 0x2122, 0x2212]
            + list(range(0x0900, 0x0980)) + [0x200C, 0x200D, 0x25CC])
for w, name in {400: "regular", 500: "medium", 600: "semibold", 700: "bold"}.items():
    f = TTFont(os.path.join(src, f"G{w}.ttf"))
    print(w, "has Hindi:", 0x0915 in f.getBestCmap())
    o = subset.Options()
    o.layout_features = ["kern", "mark", "mkmk", "liga", "ccmp", "locl", "tnum", "abvm", "blwm", "abvs", "blws", "akhn", "rphf", "rkrf",
                         "blwf", "half", "pstf", "vatu", "cjct", "pres", "psts", "haln", "nukt", "dist"]
    o.hinting = False
    o.name_IDs = [0, 1, 2, 4, 6, 13, 14]
    s = subset.Subsetter(o)
    s.populate(unicodes=UNICODES)
    s.subset(f)
    p = os.path.join(out, f"jtv_sans_{name}.ttf")
    f.save(p)
    print(p, os.path.getsize(p) // 1024, "KB")
