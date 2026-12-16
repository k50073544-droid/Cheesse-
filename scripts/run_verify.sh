#!/usr/bin/env bash
set -uo pipefail
f=$(cat out/FAIL 2>/dev/null || echo 1)
if [ "$f" != "0" ]; then
  if [ -s scan.txt ]; then
    head -250 scan.txt | while read -r l; do
      [ -n "$l" ] && echo "::error::$l"
    done
    echo "::notice::полный отчёт и дампы — в артефакте diagnostics"
  else
    echo "::error::scan.txt пуст — разведка не отработала"
  fi
  echo "::error::провалов: $f"
  exit 1
fi
echo "ключ найден, патч применён"
