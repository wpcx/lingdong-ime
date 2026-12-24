#!/usr/bin/env bash
# Manual build with SDK tools only (no Gradle, no dependency downloads).
# Lingdong IME.
set -euo pipefail
cd "$(dirname "$0")"
if [ -f "$HOME/workspace/toolchain/env.sh" ]; then
  source "$HOME/workspace/toolchain/env.sh"
fi
# Reassemble dictionary from split parts if needed
if [ -d dict-data ]; then
  [ -f app/src/main/assets/dict.txt ] || cat dict-data/dict.txt.gz.b64.part* | base64 -d | gzip -d > app/src/main/assets/dict.txt
  [ -f app/src/main/assets/bigram.txt ] || cat dict-data/bigram.txt.gz.b64.part* | base64 -d | gzip -d > app/src/main/assets/bigram.txt
  [ -f app/src/main/assets/trigram.txt ] || base64 -d dict-data/trigram.txt.gz.b64 | gzip -d > app/src/main/assets/trigram.txt
fi
SDK="$ANDROID_HOME"
BT="$SDK/build-tools/36.0.0"
ANDROID_JAR="$SDK/platforms/android-36/android.jar"
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

# resources
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest app/src/main/AndroidManifest.xml \
  -A app/src/main/assets \
  --java "$OUT/gen" \
  "$OUT/res.zip"

# java sources
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

# dex
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

# package
cp "$OUT/app-unsigned.apk" "$OUT/app-with-dex.apk"
(cd "$OUT/dex" && zip -q ../app-with-dex.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/app-with-dex.apk" "$OUT/app-aligned.apk"

# Signing key: self-signed, generated once and kept with the project
# (keystore.jks + .keystore-pass are local only, never packaged).
# Set KEYSTORE_PASS in the environment, or keep the password in
# .keystore-pass next to this script. Upgrades must reuse the same
# keystore so they install over the previous version.
PASS="${KEYSTORE_PASS:-}"
if [ -z "$PASS" ] && [ -f .keystore-pass ]; then
  PASS="$(cat .keystore-pass)"
fi
if [ -z "$PASS" ]; then
  echo "Set KEYSTORE_PASS or create .keystore-pass before building." >&2
  exit 1
fi
if [ ! -f keystore.jks ]; then
  keytool -genkeypair -keystore keystore.jks -alias lingdong \
    -keyalg RSA -keysize 2048 -validity 36500 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=Lingdong IME, O=Lingdong, C=CN"
fi
mkdir -p "$HOME/workspace/your_files"
APK_OUT="${1:-$HOME/workspace/your_files/lingdong-ime-v1.1.10.apk}"
"$BT/apksigner" sign --ks keystore.jks --ks-pass "pass:$PASS" \
  --key-pass "pass:$PASS" \
  --out "$APK_OUT" \
  "$OUT/app-aligned.apk"
echo "APK built:"
ls -la "$APK_OUT"
