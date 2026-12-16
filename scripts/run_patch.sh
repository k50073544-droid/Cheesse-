#!/usr/bin/env bash
set -uo pipefail
mkdir -p out in
fail=$(cat out/FAIL_FETCH 2>/dev/null || echo 1)
echo "$fail" > out/FAIL
trap 'echo "$fail" > out/FAIL' EXIT

i=0
for f in in/*.bin; do
  [ -f "$f" ] || continue
  i=$((i + 1))
  base="out/$i"
  echo "::group::патч $f"
  if python3 scripts/patch_apk.py "$PUBKEY" "$f" "$base"; then
    echo "патч применён"
  else
    fail=$((fail + 1))
    echo "::warning::не пропатчено, собираю разведку"
    rm -rf "$base.x" "$base.apk"
    python3 scripts/recon.py "$f" out/dump >> scan.txt 2>&1 || true
  fi
  echo "::endgroup::"
done

if [ -s scan.txt ]; then
  { echo '### Диагностика'; echo '```'; head -400 scan.txt; echo '```'; } >> "$GITHUB_STEP_SUMMARY"
fi
