#!/usr/bin/env bash
set -uo pipefail
mkdir -p out in
: > scan.txt
: > out/KEY
: > out/KEY1
i=0
fail=0
IFS=', ' read -ra LIST <<< "${URLS:-}"

for u in "${LIST[@]}"; do
  [ -z "$u" ] && continue
  i=$((i + 1))
  echo "::group::источник $i: $u"
  if python3 scripts/fetch_apk.py "$u" "in/$i.bin"; then
    ls -lh "in/$i.bin"
    { echo "=== $i ==="; python3 scripts/show_version.py "in/$i.bin"; } >> scan.txt 2>&1 || true
    python3 scripts/patch_apk.py --scan "in/$i.bin" >> scan.txt 2>&1 || true
    grep -o '^KEY [0-9a-f]\{64\}' scan.txt | awk '{print $2}' >> out/KEY || true
  else
    echo "::error::не скачалось: $u"
    fail=$((fail + 1))
  fi
  echo "::endgroup::"
done

sort -u out/KEY -o out/KEY || true
head -1 out/KEY > out/KEY1 || true
echo "$fail" > out/FAIL_FETCH

if [ -s out/KEY1 ]; then
  echo "ключ сервера: $(cat out/KEY1)"
else
  echo "::warning::ключ сервера не найден, останется встроенный"
fi
