#!/usr/bin/env bash
# Builds and signs the الماتش APK. The wrapper loads the live site, so the web
# app updates without a new APK; the copy bundled in assets/ is the offline
# fallback. Run by .github/workflows/apk.yml, which is the only supported way to
# build it: the signing key lives in the workflow's secrets so every build is
# signed with the same key and updates install over the previous app.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -n "$SDK" ] || { echo "ANDROID_HOME is not set"; exit 1; }
BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
AJAR="$(ls -d "$SDK"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -1)"
[ -n "$BT" ] && [ -n "$AJAR" ] || { echo "missing build-tools or platform in $SDK"; exit 1; }

OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/assets/data"

echo "build-tools: $BT"
echo "platform:    $AJAR"

"$BT/aapt2" compile --dir "$ROOT/android/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$AJAR" \
  --manifest "$ROOT/android/AndroidManifest.xml" \
  --java "$OUT/gen" --min-sdk-version 24 --target-sdk-version 34 "$OUT/res.zip"

find "$ROOT/android/java" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -classpath "$AJAR" -d "$OUT/classes" \
  @"$OUT/sources.txt" "$OUT/gen/com/ahmed/matach/R.java" 2>&1 | grep -v 'bootstrap class path' || true
[ -f "$OUT/classes/com/ahmed/matach/MainActivity.class" ] || { echo "javac produced no classes"; exit 1; }

"$BT/d8" --lib "$AJAR" --min-api 24 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

cp "$ROOT/index.html" "$OUT/assets/index.html"
if [ -d "$ROOT/data" ]; then cp -r "$ROOT/data/." "$OUT/assets/data/"; fi

cd "$OUT"
cp base.apk unaligned.apk
cp dex/classes.dex classes.dex
zip -q unaligned.apk classes.dex
zip -qr unaligned.apk assets
"$BT/zipalign" -f 4 unaligned.apk aligned.apk

if [ -z "${KEYSTORE_B64:-}" ]; then
  echo "KEYSTORE_B64 is not set: refusing to produce an unsigned APK"
  exit 1
fi
printf '%s' "$KEYSTORE_B64" | base64 -d > "$OUT/release.jks"

"$BT/apksigner" sign --ks "$OUT/release.jks" \
  --ks-pass "pass:${KEYSTORE_PASSWORD}" --key-pass "pass:${KEY_PASSWORD}" \
  --ks-key-alias "${KEY_ALIAS}" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT/matach.apk" "$OUT/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT/matach.apk" | head -5
"$BT/aapt2" dump badging "$OUT/matach.apk" | grep -E "^package|uses-permission" | head -8
ls -l "$OUT/matach.apk"
