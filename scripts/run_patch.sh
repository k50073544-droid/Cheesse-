#!/usr/bin/env bash
set -uo pipefail
mkdir -p out in
: > scan.txt
i=0
fail=0

IFS=', ' read -ra LIST <<< "${URLS:-}"

for u in "${LIST[@]}"; do
  [ -z "$u" ] && continue
  i=$((i + 1))
  echo "::group::источник $i: $u"
  if python3 scripts/fetch_apk.py "$u" "in/$i.bin"; then
    ls -lh "in/$i.bin"
    {
      echo "=== версия пакета $i ==="
      python3 scripts/show_version.py "in/$i.bin"
    } >> scan.txt 2>&1 || true
    if python3 scripts/patch_apk.py "$PUBKEY" "in/$i.bin" "out/$i"; then
      echo "патч применён"
      python3 scripts/patch_apk.py --scan "in/$i.bin" >> scan.txt 2>&1 || true
    else
      fail=$((fail + 1))
      echo "::warning::ключ не найден, собираю диагностику"
      rm -rf "out/$i.x" "out/$i.apk"
      python3 scripts/patch_apk.py --scan "in/$i.bin" >> scan.txt 2>&1 || true
      python3 scripts/hunt_key.py "in/$i.bin" >> scan.txt 2>&1 || true
    fi
  else
    echo "::error::не удалось скачать: $u"
    fail=$((fail + 1))
  fi
  echo "::endgroup::"
done

if [ "$i" -eq 0 ]; then
  echo "::error::ни одной ссылки не передано"
  fail=1
fi

echo "$fail" > out/FAIL

if [ -s scan.txt ]; then
  {
    echo '### Диагностика'
    echo '```'
    head -400 scan.txt
    echo '```'
  } >> "$GITHUB_STEP_SUMMARY"
fi
