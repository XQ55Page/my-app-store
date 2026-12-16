#!/bin/bash
# Removes the personal-use-only XQ55 Mohanad font from the store build of XQ55 Keyboard.
set -euo pipefail
cd "$1/app/src/main"
rm -f assets/fonts/XQ55-Mohanad-Regular.ttf
sed -i 's#<item>XQ55 Mohanad</item>##; s#<item>XQ55-Mohanad-Regular.ttf</item>##' res/values/arrays.xml
python3 - java/com/xq55/keyboard/SettingsActivity.kt <<'PY'
import re, sys
p = sys.argv[1]; s = open(p, encoding="utf-8").read()
s = re.sub(r'\\n" \+\s*"• خط XQ55 Mohanad: للاستخدام الشخصي فقط\."', '"', s)
open(p, "w", encoding="utf-8").write(s)
PY
if grep -rq "Mohanad" res java assets; then echo "Mohanad font still referenced"; exit 1; fi
