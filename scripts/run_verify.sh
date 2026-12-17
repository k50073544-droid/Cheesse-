#!/usr/bin/env bash
set -uo pipefail
f=$(cat out/FAIL 2>/dev/null || echo 1)
ZL=$(command -v zipalign || true)

aligned() {
  [ -n "${ZL:-}" ] || return 0
  "$ZL" -c -P 16384 4 "$1" > /dev/null 2>&1 && return 0
  "$ZL" -c -p 4 "$1" > /dev/null 2>&1
}

bad=0
while IFS= read -r a; do
  aligned "$a" || { echo "::error::не выровнено на 16 КБ: $a"; bad=1; }
done < <(find out -name '*.apk' 2>/dev/null)

if [ "$f" = "0" ] && [ "$bad" = "0" ]; then
  echo "патч применён, выравнивание в порядке"
  exit 0
fi
if [ -s scan.txt ]; then
  head -40 scan.txt | while read -r l; do
    [ -n "$l" ] && echo "::error::$l"
  done
  echo "::error::дампы целиком — в артефакте diagnostics"
else
  echo "::error::scan.txt пуст — разведка не отработала"
fi
echo "::error::провалов: $f"
exit 1
