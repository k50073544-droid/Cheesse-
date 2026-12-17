#!/usr/bin/env bash
set -uo pipefail
mkdir -p out in
patched=0
failed=0
fetchfail=$(cat out/FAIL_FETCH 2>/dev/null || echo 1)
trap 'echo $((failed + (patched == 0 ? 1 : 0))) > out/FAIL' EXIT

ZL=$(command -v zipalign || true)
if [ -z "$ZL" ] || ! "$ZL" -h 2>&1 | grep -q -- '-P'; then
  echo "::warning::zipalign без -P: .so останутся на 4 КБ, на Android 15+/16 КБ игра упадёт"
else
  echo "zipalign: $ZL (страницы 16 КБ поддерживаются)"
fi

i=0
for f in in/*.bin; do
  [ -f "$f" ] || continue
  i=$((i + 1))
  base="out/$i"
  echo "::group::патч $f"
  if python3 scripts/patch_apk.py "$PUBKEY" "$f" "$base"; then
    patched=$((patched + 1))
    echo "патч применён"
  else
    failed=$((failed + 1))
    echo "::warning::не пропатчено, собираю разведку"
    rm -rf "$base.x" "$base.apk"
    python3 scripts/recon.py "$f" out/dump >> scan.txt 2>&1 || true
  fi
  echo "::endgroup::"
done

if [ "$i" -eq 0 ]; then
  echo "::error::нет входных файлов, неудачных скачиваний: $fetchfail"
  { echo '### Диагностика'; echo "входных файлов нет, скачиваний не удалось: $fetchfail"; } >> "$GITHUB_STEP_SUMMARY"
fi

if [ -s scan.txt ]; then
  { echo '### Диагностика'; echo '```'; head -400 scan.txt; echo '```'; } >> "$GITHUB_STEP_SUMMARY"
fi
