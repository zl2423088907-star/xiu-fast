#!/bin/bash
# xiu fast build script (no Gradle). See README.md "Building" for prerequisites.
# Signing credentials come from environment variables only — never commit them.
set -e
ROOT="$(cd "$(dirname "$0")" && pwd)"
APP=$ROOT/app
JAVA_HOME=${JAVA_HOME:?set JAVA_HOME to JDK 17}
ANDROID_SDK=${ANDROID_SDK:-$HOME/Android/sdk}
BT=$ANDROID_SDK/build-tools/34.0.0
ANDROID_JAR=$ANDROID_SDK/platforms/android-34/android.jar
OUT=$ROOT/build
export PATH=$JAVA_HOME/bin:$PATH
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/res-compiled" "$OUT/gen" "$OUT/aar" "$OUT/assets"

# assets staged explicitly (helper licenses + rule-sets)
cp "$APP"/assets/LICENSE-*.txt "$APP/assets/geosite-cn.srs" "$APP/assets/geoip-cn.srs" \
   "$APP/assets/geosite-category-ads-all.srs" "$APP/assets/geosite-category-ru.srs" \
   "$APP/assets/geoip-ru.srs" "$APP/assets/geosite-category-ir.srs" "$APP/assets/geoip-ir.srs" \
   "$OUT/assets/"

# compile resources
$BT/aapt2 compile --dir "$APP/res" -o "$OUT/res-compiled/res.zip"
$BT/aapt2 link -o "$OUT/base.apk" -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$OUT/assets" \
  --java "$OUT/gen" \
  "$OUT/res-compiled/res.zip" \
  --auto-add-overlay

# libbox AAR (official sing-box built from source, vendor/libbox.aar)
unzip -q -o "$ROOT/vendor/libbox.aar" -d "$OUT/aar"
LIBBOX_JAR="$OUT/aar/classes.jar"

# compile java
find "$APP/src" -name "*.java" > "$OUT/sources.txt"
find "$OUT/gen" -name "*.java" >> "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -cp "$ANDROID_JAR:$LIBBOX_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

# dex (app classes + libbox classes.jar)
$BT/d8 --lib "$ANDROID_JAR" --min-api 26 --output "$OUT/dex" $(find "$OUT/classes" -name "*.class") "$LIBBOX_JAR"

# assemble apk: base + dex + native libs (deflated)
cd "$OUT"
cp base.apk unsigned.apk
zip -q -j unsigned.apk dex/classes.dex
mkdir -p staging/lib/arm64-v8a
cp "$OUT/aar/jni/arm64-v8a/libbox.so" staging/lib/arm64-v8a/
# Cold-protocol helpers: official open-source release binaries / source
# cross-builds, run from nativeLibraryDir as lib<kind>.so.
for kind in mieru juicity usque trusttunnel amneziawg ssr tor; do
  cp "$APP/jniLibs/arm64-v8a/lib$kind.so" staging/lib/arm64-v8a/
done
cd staging
zip -q -r -9 ../unsigned.apk lib
cd "$OUT"

$BT/zipalign -f -p 4 unsigned.apk aligned.apk
FINAL=$OUT/xiu-fast.apk
if [ -n "$KEYSTORE" ]; then
  : "${KEYSTORE_PASSWORD:?set KEYSTORE_PASSWORD}"
  : "${KEY_ALIAS:?set KEY_ALIAS}"
  : "${KEY_PASSWORD:?set KEY_PASSWORD}"
  $BT/apksigner sign --ks "$KEYSTORE" --ks-pass "pass:$KEYSTORE_PASSWORD" \
    --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASSWORD" \
    --out "$FINAL" aligned.apk
  $BT/apksigner verify --print-certs "$FINAL" | head -3
else
  echo "KEYSTORE not set: leaving aligned.apk unsigned"
  cp aligned.apk "$FINAL"
fi
$BT/aapt2 dump badging "$FINAL" | grep -E "package:|application-label:|native-code|launchable" || true
ls -lh "$FINAL"
sha256sum "$FINAL"
