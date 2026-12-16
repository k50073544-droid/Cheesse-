#!/usr/bin/env bash
set -uo pipefail
AS=$(command -v apksigner || find "$ANDROID_SDK_ROOT" -name apksigner -type f | head -1 || true)
mapfile -t APKS < <(find out app/build/outputs -name '*.apk' 2>/dev/null)

if [ "${#APKS[@]}" -gt 0 ] && [ -n "$AS" ]; then
  if keytool -genkeypair -noprompt -keystore ks.jks -storepass bsbot123 -keypass bsbot123 \
       -alias k -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=bsbot"; then
    for f in "${APKS[@]}"; do
      if "$AS" sign --ks ks.jks --ks-pass pass:bsbot123 --key-pass pass:bsbot123 --out "$f.s" "$f"; then
        mv "$f.s" "$f"
        "$AS" verify "$f" > /dev/null 2>&1 || echo "::warning::verify не прошёл: $f"
      else
        echo "::warning::не подписан $f"
      fi
    done
  fi
else
  echo "подписывать нечего"
fi

for d in out/*.x; do
  [ -d "$d" ] || continue
  n="$(basename "${d%.x}")"
  (cd "$d" && zip -qr "../$n.xapk" .)
  rm -rf "$d"
done
