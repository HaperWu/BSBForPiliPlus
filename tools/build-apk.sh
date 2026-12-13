#!/usr/bin/env bash
# Build BSBForPiliPlus without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
#
# Requires:
#   SDK        Android SDK with platforms/android-34 and build-tools/34.0.0
#   JDK        a full JDK (>= 11) providing javac
#   XPJAR      Xposed API jar (de.robv.android.xposed.*, e.g. api-82.jar)
#
# Override anything through the environment, e.g.
#   SDK=/opt/android-sdk JDK=/usr/lib/jvm/java-21-openjdk XPJAR=/opt/api-82.jar ./tools/build-apk.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${SDK:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/tmp/toolchain/sdk}}}"
JDK="${JDK:-/tmp/toolchain/jdk}"
XPJAR="${XPJAR:-/tmp/toolchain/xp.jar}"
if [ -z "${BUILD_TOOLS:-}" ]; then
    # newest installed build-tools (the d8 in 34.0.0 crashes on anonymous inner classes)
    BUILD_TOOLS="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)"
fi
PLATFORM="${PLATFORM:-$SDK/platforms/android-34/android.jar}"
MIN_API="${MIN_API:-24}"
OUT="$ROOT/build"
APP="$ROOT/app/src/main"
NAME="BSBForPiliPlus"

for tool in "$JDK/bin/javac" "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$PLATFORM"; do
    [ -e "$tool" ] || { echo "missing: $tool" >&2; exit 1; }
done
[ -e "$XPJAR" ] || { echo "missing Xposed API jar: $XPJAR" >&2; exit 1; }

rm -rf "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/res"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/res"

echo "==> aapt2 compile"
"$BUILD_TOOLS/aapt2" compile --dir "$APP/res" -o "$OUT/res/resources.zip"

# AGP 8 refuses a package attribute in the source manifest (it uses `namespace`), so the
# package name is injected into a generated copy for this command line build.
PKG="$(sed -n 's/.*namespace "\([^"]*\)".*/\1/p' "$ROOT/app/build.gradle" | head -1)"
PKG="${PKG:-io.github.haperwu.bsbforpiliplus}"
sed "s|<manifest |<manifest package=\"$PKG\" |" "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"

echo "==> aapt2 link"
"$BUILD_TOOLS/aapt2" link \
    -o "$OUT/base.apk" \
    -I "$PLATFORM" \
    --manifest "$OUT/AndroidManifest.xml" \
    -R "$OUT/res/resources.zip" \
    -A "$APP/assets" \
    --java "$OUT/gen" \
    --min-sdk-version "$MIN_API" \
    --target-sdk-version 34 \
    --auto-add-overlay

echo "==> javac"
mapfile -t SOURCES < <(find "$APP/java" "$OUT/gen" -name '*.java')
"$JDK/bin/javac" \
    --release 11 \
    -nowarn \
    -classpath "$PLATFORM:$XPJAR" \
    -d "$OUT/classes" \
    "${SOURCES[@]}"

echo "==> d8"
mapfile -t CLASSES < <(find "$OUT/classes" -name '*.class')
"$JDK/bin/java" -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.D8 \
    --release \
    --min-api "$MIN_API" \
    --lib "$PLATFORM" \
    --output "$OUT/dex" \
    "${CLASSES[@]}"

echo "==> package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -j "$OUT/unsigned.apk" classes.dex)
"$BUILD_TOOLS/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KEYSTORE="$ROOT/build/bsb-release.jks"
if [ ! -f "$KEYSTORE" ]; then
    echo "==> generating signing key (store/key password: bsbforpiliplus)"
    "$JDK/bin/keytool" -genkeypair \
        -keystore "$KEYSTORE" \
        -alias bsb \
        -storepass bsbforpiliplus \
        -keypass bsbforpiliplus \
        -dname "CN=BSBForPiliPlus, O=HaperWu" \
        -keyalg RSA -keysize 2048 -validity 10000 >/dev/null 2>&1
fi

echo "==> apksigner"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias bsb \
    --ks-pass pass:bsbforpiliplus \
    --key-pass pass:bsbforpiliplus \
    --out "$OUT/$NAME.apk" \
    "$OUT/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT/$NAME.apk" | head -4
rm -f "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/aligned.apk"
echo "APK: $OUT/$NAME.apk"
