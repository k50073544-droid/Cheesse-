#!/usr/bin/env bash
set -uo pipefail
SDK="${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}"
AS=$(command -v apksigner || find "$SDK" -name apksigner -type f 2>/dev/null | head -1 || true)
ZL=$(command -v zipalign || find "$SDK" -name zipalign -type f 2>/dev/null | head -1 || true)
export ZIPALIGN="${ZL:-}"
mapfile -t APKS < <(find out app/build/outputs -name '*.apk' 2>/dev/null)

KS="${GITHUB_WORKSPACE:-.}/signing/bsbot.jks"
mkdir -p "$(dirname "$KS")"

if [ "${#APKS[@]}" -eq 0 ]; then
  echo "подписывать нечего"
else
  if [ -z "$AS" ]; then
    echo "::error::apksigner не найден"
  else
    if [ ! -f "$KS" ]; then
      if keytool -genkeypair -noprompt -keystore "$KS" -storepass bsbot123 -keypass bsbot123 \
           -alias k -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=bsbot"; then
        echo "::warning::ключ создан заново — закоммить signing/bsbot.jks, иначе обновления не встанут поверх"
      else
        echo "::error::keystore не создан"
        exit 1
      fi
    fi

    FP=$(keytool -list -v -keystore "$KS" -storepass bsbot123 -alias k 2>/dev/null \
         | grep -m1 'SHA256:' || true)
    echo "ключ подписи: ${FP:-не прочитан}"

    for f in "${APKS[@]}"; do
      if "$AS" sign --ks "$KS" --ks-pass pass:bsbot123 --key-pass pass:bsbot123 --out "$f.s" "$f"; then
        mv "$f.s" "$f"
        "$AS" verify "$f" > /dev/null 2>&1 || echo "::warning::verify не прошёл: $f"
      else
        echo "::warning::не подписан $f"
      fi
    done
  fi
fi

for d in out/*.x; do
  [ -d "$d" ] || continue
  n="$(basename "${d%.x}")"
  (cd "$d" && zip -qr "../$n.xapk" .)
  rm -rf "$d"
done
