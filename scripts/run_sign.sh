#!/usr/bin/env bash
set -uo pipefail
SDK="${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}"
AS=$(command -v apksigner || find "$SDK" -name apksigner -type f 2>/dev/null | sort -r | head -1 || true)
ZL=$(command -v zipalign || find "$SDK" -name zipalign -type f 2>/dev/null | sort -r | head -1 || true)
export ZIPALIGN="${ZL:-}"
mapfile -t APKS < <(find out app/build/outputs -name '*.apk' 2>/dev/null)

# выравнивание проверяем ПОСЛЕ подписи: zipalign после apksigner убил бы v2
aligned() {
  [ -n "${ZL:-}" ] || return 0
  "$ZL" -c -P 16384 4 "$1" > /dev/null 2>&1 && return 0
  "$ZL" -c -p 4 "$1" > /dev/null 2>&1
}

KS="${GITHUB_WORKSPACE:-.}/signing/bsbot.jks"
mkdir -p "$(dirname "$KS")"
bad=0

if [ "${#APKS[@]}" -eq 0 ]; then
  echo "подписывать нечего"
else
  if [ -z "$AS" ]; then
    echo "::error::apksigner не найден"
    bad=1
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
      if ! "$AS" sign --ks "$KS" --ks-pass pass:bsbot123 --key-pass pass:bsbot123 --out "$f.s" "$f"; then
        echo "::error::не подписан $f"
        bad=1
        continue
      fi
      mv "$f.s" "$f"
      if ! "$AS" verify "$f" > /dev/null 2>&1; then
        echo "::error::подпись не проверяется: $f"
        bad=1
      fi
      case "$f" in
        out/*) aligned "$f" || { echo "::error::не выровнено на 16 КБ: $f"; bad=1; } ;;
      esac
    done
  fi
fi

for d in out/*.x; do
  [ -d "$d" ] || continue
  n="$(basename "${d%.x}")"
  (cd "$d" && zip -qr "../$n.xapk" .)
  rm -rf "$d"
done

exit "$bad"
