#!/usr/bin/env bash
set -uo pipefail
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"
export ANDROID_SDK_ROOT="$SDK"
echo "ANDROID_SDK_ROOT=$SDK" >> "$GITHUB_ENV"
echo "sdk.dir=$SDK" > local.properties
SM=$(find "$SDK" -name sdkmanager -type f 2>/dev/null | head -1)
if [ -n "$SM" ]; then
  yes | "$SM" --sdk_root="$SDK" --licenses > /dev/null 2>&1 || true
  # zipalign -P 16384 появился в build-tools 35. На 34-й .so остаются
  # выровненными на 4 КБ, и на устройствах с 16-КБ страницами игра падает.
  for bt in 36.0.0 35.0.0 34.0.0; do
    yes | "$SM" --sdk_root="$SDK" "build-tools;$bt" > /dev/null 2>&1 || true
  done
  yes | "$SM" --sdk_root="$SDK" "platforms;android-35" "platform-tools" || true
fi
# порядок важен: последняя строка встаёт в PATH раньше, значит 36 выигрывает
for bt in 34.0.0 35.0.0 36.0.0; do
  [ -d "$SDK/build-tools/$bt" ] && echo "$SDK/build-tools/$bt" >> "$GITHUB_PATH"
done
echo "$SDK/platform-tools" >> "$GITHUB_PATH"
echo "SDK=$SDK"
