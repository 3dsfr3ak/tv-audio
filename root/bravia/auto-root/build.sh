#!/usr/bin/env bash
# Builds bravia-root.apk (runs inside container; cwd = project app/ dir).
set -euo pipefail
if [ ! -s assets/adbkey ]; then
    echo "error: assets/adbkey is missing." >&2
    echo "Copy your own private ADB key (the key authorized on the TV's adbd) to" >&2
    echo "auto-root/assets/adbkey before building. Never commit it: it is embedded" >&2
    echo "into the APK." >&2
    exit 1
fi
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
NDK="${ANDROID_NDK_ROOT:-/opt/android-ndk}"
CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi27-clang"
OUT="${OUT:-/tmp/bravia-root-out}"
KS="${KEYSTORE:-/work/bravia.jks}"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/lib/armeabi-v7a"

"$CC" -O2 -Wall -Wextra -shared -fPIC -o "$OUT/lib/armeabi-v7a/libbraviaroot.so" jni/braviaroot.c -llog
javac -source 8 -target 8 -Xlint:-options -encoding UTF-8 -cp "$JAR" -d "$OUT/classes" $(find src -name '*.java')
"$BT/d8" --lib "$JAR" --min-api 27 --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
"$BT/aapt2" link -o "$OUT/base.apk" --manifest AndroidManifest.xml -I "$JAR" -A assets
(cd "$OUT/dex" && jar uf ../base.apk classes.dex)
(cd "$OUT" && jar uf base.apk lib)
"$BT/zipalign" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
if [ ! -s "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storetype JKS -storepass android -keypass android \
        -alias braviaroot -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Bravia Root" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/bravia-root.apk" "$OUT/aligned.apk" >/dev/null
echo "built $OUT/bravia-root.apk ($(stat -c %s "$OUT/bravia-root.apk") bytes)" >&2
base64 -w0 "$OUT/bravia-root.apk"
