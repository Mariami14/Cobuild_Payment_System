#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
for name in buyer control merchant-c merchant-b merchant-a payment-mock; do
  file=".runtime/$name.pid"
  [[ -f "$file" ]] || continue
  pid=$(cat "$file")
  if [[ "$pid" =~ ^[0-9]+$ ]] && ps -p "$pid" -o args= | grep -Eq -- '-jar (buyer|control|merchant|payment-mock)/target/|-jar release/(buyer|control|merchant|payment-mock)\.jar'; then
    kill "$pid" 2>/dev/null || true
    for _ in {1..20}; do
      ps -p "$pid" -o args= | grep -q -- '-jar ' || break
      sleep 0.2
    done
  fi
  rm -f "$file"
done
