#!/usr/bin/env python3
"""Builds assets/quran.txt for the app from the Tanzil Quran text.

The text is the Tanzil Quran text (Uthmani, version 1.1), copied verbatim. Tanzil's terms:
"Permission is granted to copy and distribute verbatim copies of the Quran text provided
here, but changing the text is not allowed. The text can be used in any website or
application, provided that its source (Tanzil Project) is clearly indicated, and a link is
made to tanzil.net to enable users to keep track of changes."
The app names the source and links tanzil.net on the reading screen. This script never edits
a letter of the text; it only joins each ayah with its page number from Tanzil's metadata
(quran-data.xml, which states its own licence: cc-by).

Output, one ayah per line: sura|aya|page|text
"""
import os
import re
import sys
import urllib.request

TEXT_URL = "https://tanzil.net/pub/download/index.php?quranType=uthmani&outType=txt-2&agree=true"
META_URL = "https://tanzil.net/res/text/metadata/quran-data.xml"
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "assets", "quran.txt")


def fetch(url, tries=4):
    last = None
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "quran-app-build/8.0"})
            with urllib.request.urlopen(req, timeout=120) as r:
                return r.read()
        except Exception as e:      # network flake or a slow mirror
            last = e
            print("fetch failed (%d): %s" % (i + 1, e), file=sys.stderr)
    raise SystemExit("could not fetch %s: %s" % (url, last))


def main():
    text = fetch(TEXT_URL).decode("utf-8")
    meta = fetch(META_URL).decode("utf-8")

    marks = [(int(s), int(a), int(p)) for p, s, a in
             re.findall(r'<page index="(\d+)" sura="(\d+)" aya="(\d+)"', meta)]
    if len(marks) != 604:
        raise SystemExit("expected 604 page marks, got %d" % len(marks))
    starts = sorted((s, a, p) for s, a, p in marks)

    rows = [ln for ln in text.splitlines() if ln.strip() and not ln.startswith("#")]
    if len(rows) != 6236:
        raise SystemExit("expected 6236 ayahs, got %d" % len(rows))

    out = []
    pi, cur = 0, starts[0][2]
    for ln in rows:
        parts = ln.split("|")
        if len(parts) < 3:
            raise SystemExit("malformed ayah line: %r" % ln[:60])
        s, a = int(parts[0]), int(parts[1])
        body = "|".join(parts[2:]).rstrip("|")
        while pi + 1 < len(starts) and (starts[pi + 1][0], starts[pi + 1][1]) <= (s, a):
            pi += 1
            cur = starts[pi][2]
        out.append("%d|%d|%d|%s" % (s, a, cur, body))

    suras = {r[0] for r in (o.split("|", 3)[:1] for o in out)}
    if len(suras) != 114:
        raise SystemExit("expected 114 surahs, got %d" % len(suras))
    if len({o.split("|")[2] for o in out}) != 604:
        raise SystemExit("the page mapping does not cover all 604 pages")

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("wrote %s: %d ayahs, %d bytes" % (OUT, len(out), os.path.getsize(OUT)))


if __name__ == "__main__":
    main()
