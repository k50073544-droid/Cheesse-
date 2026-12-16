#!/usr/bin/env bash
set -uo pipefail
SDK=$ANDROID_SDK_ROOT
SM=$(find "$SDK" -name sdkmanager -type f | head -1)
yes | "$SM" --sdk_root="$SDK" --licenses > /dev/null 2>&1 || true
yes | "$SM" --sdk_root="$SDK" "platforms;android-34" "build-tools;34.0.0" "platform-tools" || true
echo "$SDK/build-tools/34.0.0" >> "$GITHUB_PATH"
echo "$SDK/platform-tools" >> "$GITHUB_PATH"
