#!/bin/bash
# Removes the personal-use-only XQ55 Mohanad font from the store build of XQ55 Keyboard:
# the font file, its entries in the font lists, and its line in the About text, in every language.
set -euo pipefail
cd "$1/app/src/main"
rm -f assets/fonts/XQ55-Mohanad-Regular.ttf
python3 - <<'PY'
import glob, re
for p in glob.glob("res/**/*.xml", recursive=True) + glob.glob("java/**/*.kt", recursive=True):
    s = open(p, encoding="utf-8").read()
    if "Mohanad" not in s:
        continue
    t = re.sub(r"<item>\s*XQ55[ -]Mohanad[^<]*</item>", "", s)            # font lists
    t = re.sub(r"(\\n)+•[^•<\"]*Mohanad[^•<\"\\]*", "", t)                # About text line (strings.xml)
    t = re.sub(r'\\n" \+\s*"•[^"]*Mohanad[^"]*"', '"', t)                 # About text line (Kotlin)
    open(p, "w", encoding="utf-8").write(t)
PY
if grep -rq "Mohanad" res java assets; then grep -rn "Mohanad" res java assets | cut -c1-200; echo "Mohanad font still referenced"; exit 1; fi
