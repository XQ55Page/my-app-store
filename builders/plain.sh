#!/bin/bash
# Builds an unsigned, aligned APK from a project without Gradle
# (AndroidManifest.xml, res/, src/, optional assets/ at the top of the folder).
# Usage: plain.sh SOURCE_DIR OUT_APK
set -euo pipefail
SRC=$(cd "$1" && pwd); OUT=$2
SDK=${ANDROID_HOME:?set ANDROID_HOME}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$SDK"/platforms/android-* | sort -V | tail -1)/android.jar
W=$(mktemp -d)
MIN=$(grep -oP 'android:minSdkVersion="\K\d+' "$SRC/AndroidManifest.xml" || echo 23)

"$BT/aapt2" compile --dir "$SRC/res" -o "$W/res.zip"
ASSETS=(); [ -d "$SRC/assets" ] && ASSETS=(-A "$SRC/assets")
mkdir -p "$W/gen" "$W/classes" "$W/dex"
"$BT/aapt2" link -o "$W/app.apk" -I "$JAR" --manifest "$SRC/AndroidManifest.xml" "${ASSETS[@]}" \
  --java "$W/gen" "$W/res.zip"
javac -encoding UTF-8 --release 11 -nowarn -Xlint:none -cp "$JAR" -d "$W/classes" \
  $(find "$SRC/src" "$W/gen" -name '*.java') 2>&1 | grep -vE '^Note:|Picked up' || true
[ -n "$(find "$W/classes" -name '*.class' | head -1)" ] || { echo "javac failed"; exit 1; }
"$BT/d8" --release --min-api "$MIN" --lib "$JAR" --output "$W/dex" $(find "$W/classes" -name '*.class')
(cd "$W/dex" && zip -q "$W/app.apk" classes*.dex)
"$BT/zipalign" -f -p 4 "$W/app.apk" "$OUT"
rm -rf "$W"
