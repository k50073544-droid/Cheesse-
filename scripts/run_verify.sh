#!/usr/bin/env bash
set -uo pipefail
f=$(cat out/FAIL 2>/dev/null || echo 1)
if [ "$f" != "0" ]; then
  if [ -s scan.txt ]; then
    while read -r l; do
      echo "::error::$l"
    done < <(grep -E '^\[(OLD|ed25519|p256)' scan.txt | head -10)
  fi
  echo "::error::провалов: $f"
  exit 1
fi
