#!/usr/bin/env bash
set -uo pipefail
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
export ANDROID_SDK_ROOT="$SDK"
echo "ANDROID_SDK_ROOT=$SDK" >> "$GITHUB_ENV"
echo "sdk.dir=$SDK" > local.properties
SM=$(find "$SDK" -name sdkmanager -type f 2>/dev/null | head -1)
if [ -n "$SM" ]; then
  yes | "$SM" --sdk_root="$SDK" --licenses > /dev/null 2>&1 || true
  yes | "$SM" --sdk_root="$SDK" "platforms;android-34" "build-tools;34.0.0" "platform-tools" || true
fi
echo "$SDK/build-tools/34.0.0" >> "$GITHUB_PATH"
echo "$SDK/platform-tools" >> "$GITHUB_PATH"
echo "SDK=$SDK"
