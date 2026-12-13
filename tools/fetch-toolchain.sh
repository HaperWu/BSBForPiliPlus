#!/usr/bin/env bash
# Provisions everything tools/build-apk.sh needs on a plain Linux box:
#   JDK 21, Android SDK (platform 34 + build-tools 35), classic Xposed API jar.
#
# Usage: ./tools/fetch-toolchain.sh [DEST]      (default DEST=/tmp/toolchain)
set -euo pipefail

DEST="${1:-/tmp/toolchain}"
JDK_URL="https://mirrors.tuna.tsinghua.edu.cn/Adoptium/21/jdk/x64/linux/OpenJDK21U-jdk_x64_linux_hotspot_21.0.13.1_2.tar.gz"
CMD_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
XP_URL="https://maven.aliyun.com/repository/public/de/robv/android/xposed/api/82/api-82.jar"

mkdir -p "$DEST"
cd "$DEST"

if [ ! -x "$DEST/jdk/bin/javac" ]; then
    echo "==> JDK 21"
    curl -fL --retry 3 -o jdk21.tar.gz "$JDK_URL"
    mkdir -p jdk
    tar xzf jdk21.tar.gz -C jdk --strip-components=1
fi
export JAVA_HOME="$DEST/jdk"
export PATH="$JAVA_HOME/bin:$PATH"

if [ ! -x "$DEST/sdk/cmdline-tools/latest/bin/sdkmanager" ]; then
    echo "==> Android cmdline-tools"
    curl -fL --retry 3 -o cmdline-tools.zip "$CMD_TOOLS_URL"
    rm -rf sdk/cmdline-tools && mkdir -p sdk/cmdline-tools
    unzip -q cmdline-tools.zip -d sdk/cmdline-tools
    mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest
fi

echo "==> SDK packages"
yes | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root="$DEST/sdk" \
    --licenses >/dev/null 2>&1 || true
yes | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root="$DEST/sdk" \
    "platforms;android-34" "build-tools;35.0.0" >/dev/null

if [ ! -f "$DEST/xp.jar" ]; then
    echo "==> Xposed API 82"
    curl -fL --retry 3 -o xp.jar "$XP_URL"
fi

echo
echo "toolchain ready in $DEST"
echo "build with: SDK=$DEST/sdk JDK=$DEST/jdk XPJAR=$DEST/xp.jar ./tools/build-apk.sh"
