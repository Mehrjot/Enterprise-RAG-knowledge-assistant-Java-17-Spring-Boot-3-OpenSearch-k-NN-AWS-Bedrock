#!/usr/bin/env bash
# EngineDoc helper commands. Run: ./scripts.sh <command>
set -euo pipefail
BASE="${BASE:-http://localhost:8080}"

# Prefer the wrapper if it has been generated, else fall back to system Maven.
# Neither is needed for `up` / `demo` — those build inside Docker.
if [ -x ./mvnw ]; then MVN=./mvnw
elif command -v mvn >/dev/null 2>&1; then MVN=mvn
else MVN=""
fi

require_mvn() {
  if [ -z "$MVN" ]; then
    echo "No Maven found. Either:"
    echo "  - install Maven and run: mvn -N wrapper:wrapper -Dmaven=3.9.6"
    echo "  - or skip it entirely and use: ./scripts.sh up   (builds in Docker)"
    exit 1
  fi
}

case "${1:-help}" in

  up)
    docker compose up -d --build
    echo "Waiting for health..."
    for i in $(seq 1 40); do
      if curl -sf "$BASE/actuator/health" >/dev/null 2>&1; then
        echo "Ready at $BASE"; exit 0
      fi
      sleep 3
    done
    echo "Timed out. Check: docker compose logs app"; exit 1
    ;;

  down)    docker compose down -v ;;
  logs)    docker compose logs -f app ;;
  test)    require_mvn; "$MVN" -B test ;;
  build)   require_mvn; "$MVN" -B clean package ;;

  ingest)
    curl -sf -X POST "$BASE/api/v1/ingest" | python3 -m json.tool
    ;;

  ask)
    Q="${2:?usage: ./scripts.sh ask \"your question\"}"
    curl -sf -X POST "$BASE/api/v1/ask" \
      -H 'Content-Type: application/json' \
      -d "$(python3 -c 'import json,sys; print(json.dumps({"question":sys.argv[1],"sessionId":"cli"}))' "$Q")" \
      | python3 -m json.tool
    ;;

  eval)
    echo "Running golden set — these are the numbers for your resume."
    curl -sf -X POST "$BASE/api/v1/eval/run?topK=${2:-8}" | python3 -m json.tool
    ;;

  reset)
    curl -sf -X DELETE "$BASE/api/v1/ingest/index" && echo "Index reset."
    ;;

  demo)
    "$0" up && "$0" ingest && sleep 2
    "$0" ask "What is the maximum retry count for the ingestion pipeline?"
    "$0" ask "Who won the 2019 Cricket World Cup?"
    "$0" eval
    ;;

  *)
    cat <<'HELP'
EngineDoc commands:
  ./scripts.sh up                 Start OpenSearch + app
  ./scripts.sh down               Stop and remove volumes
  ./scripts.sh ingest             Index sample-docs/
  ./scripts.sh ask "question"     Query the service
  ./scripts.sh eval [topK]        Run the golden set, print metrics
  ./scripts.sh reset              Drop and recreate the index
  ./scripts.sh test               Run the test suite
  ./scripts.sh logs               Tail app logs
  ./scripts.sh demo               Full walkthrough end to end
HELP
    ;;
esac
