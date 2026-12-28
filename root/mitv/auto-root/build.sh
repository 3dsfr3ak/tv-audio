#!/usr/bin/env bash
# Builds mitv-root.apk inside container (cwd = app dir).
set -euo pipefail
if [ ! -s assets/reclaim64 ] || [ ! -s assets/trigger32 ]; then
    echo "error: assets/reclaim64 and assets/trigger32 are missing." >&2
    echo "Build them from ../exploit (bash build.sh) and copy build/reclaim64 and" >&2
    echo "build/trigger32 into this app's assets/ directory." >&2
    exit 1
fi
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
OUT=/tmp/mitv-root-out
KS=/work/mitv.jks
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex"
javac -source 8 -target 8 -Xlint:-options -encoding UTF-8 -cp "$JAR" -d "$OUT/classes" $(find src -name '*.java')
"$BT/d8" --lib "$JAR" --min-api 27 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
"$BT/aapt2" link -o "$OUT/base.apk" --manifest AndroidManifest.xml -I "$JAR" -A assets
(cd "$OUT/dex" && jar uf ../base.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
if [ ! -s "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storetype JKS -storepass android -keypass android \
        -alias mitvroot -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=MiTV Root" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/mitv-root.apk" "$OUT/aligned.apk" >/dev/null
cp "$OUT/mitv-root.apk" /work/mitv-root.apk
echo "built /work/mitv-root.apk ($(stat -c %s /work/mitv-root.apk) bytes)" >&2
