#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ ! -s .env ]]; then echo 'Create .env from .env.example before starting.'; exit 1; fi
mkdir -p logs data .runtime
java_cmd=java
if [[ -n "${JAVA_HOME:-}" ]]; then java_cmd="$JAVA_HOME/bin/java"; fi
"$java_cmd" -version 2>&1 | grep -Eq 'version "21([."]|$)' || { echo 'Set JAVA_HOME to Java 21.'; exit 1; }
started=()
cleanup() {
  for sid in "${started[@]}"; do kill "$sid" 2>/dev/null || true; done
}
trap cleanup ERR
start() {
  local name=$1 module=$2 port=$3 merchant=${4:-A}
  local jar="$module/target/$module.jar"
  if [[ ! -f "$jar" ]]; then jar="release/$module.jar"; fi
  if [[ ! -f "$jar" ]]; then echo "Missing $jar. Run ./mvnw clean package."; return 1; fi
  if curl -s --max-time 1 "http://127.0.0.1:$port/" >/dev/null; then echo "Port $port is in use. Run ./stop-all.sh first."; return 1; fi
  if [[ -f .runtime/$name.pid ]] && ps -p "$(cat ".runtime/$name.pid")" -o args= | grep -Fq -- "-jar $jar"; then echo "$name is already running."; return 1; fi
  SERVER_PORT=$port MERCHANT_ID=$merchant DB_NAME=$name nohup "$java_cmd" -XX:ActiveProcessorCount=2 -Xmx256m -jar "$jar" >"logs/$name.log" 2>&1 < /dev/null &
  local pid=$!
  started+=("$pid")
  printf '%s\n' "$pid" > ".runtime/$name.pid"
  for _ in {1..90}; do
    if ! kill -0 "$pid" 2>/dev/null; then echo "$name failed. See logs/$name.log."; return 1; fi
    if curl -fsS --max-time 1 "http://127.0.0.1:$port/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; then echo "$name :$port UP"; return 0; fi
    sleep 1
  done
  echo "$name failed its health check. See logs/$name.log."; return 1
}
start payment-mock payment-mock 8091
start merchant-a merchant 8081 A
start merchant-b merchant 8082 B
start merchant-c merchant 8083 C
start control control 8090
start buyer buyer 8080
echo 'Open http://localhost:8080'
