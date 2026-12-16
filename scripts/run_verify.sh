#!/usr/bin/env bash
set -uo pipefail
f=$(cat out/FAIL 2>/dev/null || echo 1)
if [ "$f" = "0" ]; then
  echo "патч применён"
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
