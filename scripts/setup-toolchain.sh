#!/usr/bin/env bash
# Installs JDK 21 and the Android SDK into the user's home directory (no root needed).
set -euo pipefail

JDK_DIR="${JDK_DIR:-$HOME/.local/jdk-21}"
SDK_DIR="${ANDROID_HOME:-$HOME/Android/Sdk}"
PLATFORM="${ANDROID_PLATFORM:-android-37.1}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-37.0.0}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

if [ ! -x "$JDK_DIR/bin/java" ]; then
  echo "==> Installing Temurin JDK 21 to $JDK_DIR"
  url=$(curl -fsSL "https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=linux" \
    | grep -o '"link" *: *"[^"]*tar.gz"' | head -1 | sed 's/.*"\(https[^"]*\)"/\1/')
  curl -fsSL "$url" -o "$TMP/jdk.tar.gz"
  mkdir -p "$JDK_DIR"
  tar -xzf "$TMP/jdk.tar.gz" -C "$JDK_DIR" --strip-components=1
fi
export JAVA_HOME="$JDK_DIR"

if [ ! -x "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo "==> Installing Android cmdline-tools to $SDK_DIR"
  rev=$(curl -fsSL https://dl.google.com/android/repository/repository2-3.xml \
    | grep -o 'commandlinetools-linux-[0-9]*_latest.zip' | sed 's/[^0-9]//g' | sort -n | tail -1)
  curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-${rev}_latest.zip" -o "$TMP/clt.zip"
  mkdir -p "$SDK_DIR/cmdline-tools"
  (cd "$TMP" && unzip -q clt.zip)
  rm -rf "$SDK_DIR/cmdline-tools/latest"
  mv "$TMP/cmdline-tools" "$SDK_DIR/cmdline-tools/latest"
fi

echo "==> Installing SDK packages"
yes | "$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" --licenses >/dev/null
"$SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_DIR" \
  "platform-tools" "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS"

echo
echo "Done. Add to your shell profile:"
echo "  export JAVA_HOME=$JDK_DIR"
echo "  export ANDROID_HOME=$SDK_DIR"
echo "  export PATH=\$JAVA_HOME/bin:\$ANDROID_HOME/platform-tools:\$PATH"
