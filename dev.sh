#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOG_DIR="$SCRIPT_DIR/logs"
PID_FILE="$SCRIPT_DIR/.dev.pids"

# ── Colours ───────────────────────────────────────────────────────────────────
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
RED='\033[0;31m'
CYAN='\033[0;36m'
BOLD='\033[1m'
NC='\033[0m'

ok()      { echo -e "  ${GREEN}✔${NC}  $1"; }
pending() { echo -e "  ${YELLOW}…${NC}  $1"; }
err()     { echo -e "  ${RED}✖${NC}  $1"; }
info()    { echo -e "\n${BOLD}${CYAN}▶ $1${NC}"; }

IS_WINDOWS=false
[[ "$OSTYPE" == "msys" || "$OSTYPE" == "cygwin" || "${OS:-}" == "Windows_NT" ]] && IS_WINDOWS=true

check_port() {
  curl -s --connect-timeout 1 "http://localhost:$1/" > /dev/null 2>&1
}

wait_for_http() {
  local name=$1 health_url=$2 display_url=$3 attempts=${4:-12} log_hint=${5:-logs/docker.log}
  pending "Waiting for $name (up to $((attempts * 5))s)..."
  for i in $(seq 1 "$attempts"); do
    if curl -sf --connect-timeout 2 "$health_url" > /dev/null 2>&1; then
      ok "$name is healthy → $display_url"
      return 0
    fi
    sleep 5
  done
  err "$name did not respond in time — check $log_hint"
  exit 1
}

kill_port() {
  local port=$1
  if $IS_WINDOWS; then
    local pid
    pid=$(netstat -ano 2>/dev/null | grep ":${port} " | grep -i listen | awk '{print $NF}' | head -1 || true)
    if [[ -n "$pid" && "$pid" != "0" ]]; then
      taskkill //PID "$pid" //F //T > /dev/null 2>&1 || true
    fi
  else
    local pid
    pid=$(lsof -ti ":$port" 2>/dev/null || true)
    [[ -n "$pid" ]] && kill -9 $pid 2>/dev/null || true
  fi
}

anything_running() {
  docker compose -f "$SCRIPT_DIR/infra/docker-compose.yml" ps --quiet 2>/dev/null | grep -q . \
    || [ -f "$PID_FILE" ]
}

log_with_ts() {
  awk '{ print strftime("[%Y-%m-%d %H:%M:%S]"), $0; fflush() }' > "$1"
}

check_docker() {
  if ! command -v docker &> /dev/null; then
    err "Docker is not installed or not on PATH"
    echo -e "  Install Docker Desktop from https://www.docker.com/products/docker-desktop"
    exit 1
  fi
  if ! docker info &> /dev/null; then
    err "Docker daemon is not running"
    echo -e "  Start Docker Desktop and try again."
    exit 1
  fi
}

# ── Ctrl+C handler ────────────────────────────────────────────────────────────
on_exit() {
  echo ""
  teardown
  exit 0
}
trap on_exit SIGINT SIGTERM

# ── Teardown ──────────────────────────────────────────────────────────────────
teardown() {
  info "Stopping services"

  if [ -f "$PID_FILE" ]; then
    while IFS= read -r pid; do
      if $IS_WINDOWS; then
        taskkill //PID "$pid" //F //T > /dev/null 2>&1 || true
      else
        kill -TERM "$pid" 2>/dev/null || true
      fi
    done < "$PID_FILE"
    rm -f "$PID_FILE"
  fi

  for port in 9090 9095 4200 4300 4400 8082; do
    kill_port "$port"
  done

  docker rm -f clinic-swagger-ui > /dev/null 2>&1 || true
  docker compose -f "$SCRIPT_DIR/infra/docker-compose.yml" down > /dev/null 2>&1 || true
  ok "All services stopped"
}

# ── Startup ───────────────────────────────────────────────────────────────────
startup() {
  check_docker
  mkdir -p "$LOG_DIR"
  > "$PID_FILE"
  rm -f "$LOG_DIR"/*.log

  # 1. Infrastructure
  info "Infrastructure (Postgres + HAPI FHIR + Prometheus + Grafana)"

  docker compose -f "$SCRIPT_DIR/infra/docker-compose.yml" up -d --build > "$LOG_DIR/docker.log" 2>&1
  ok "Containers started (logs → logs/docker.log)"

  # Poll the FHIR metadata endpoint directly — faster than waiting for Docker's
  # healthcheck (which has a 60s start_period before it even begins checking).
  pending "Waiting for HAPI FHIR on :8080 (up to 120s)..."
  HAPI_UP=false
  for i in $(seq 1 24); do
    if curl -sf --connect-timeout 2 http://localhost:8080/fhir/metadata > /dev/null 2>&1; then
      HAPI_UP=true
      break
    fi
    sleep 5
  done

  if $HAPI_UP; then
    ok "HAPI FHIR is healthy → http://localhost:8080/fhir"
  else
    err "HAPI FHIR did not respond in time — check logs/docker.log"
    exit 1
  fi

  wait_for_http "Prometheus" "http://localhost:9091/-/healthy" "http://localhost:9091"
  wait_for_http "Grafana" "http://localhost:3000/api/health" "http://localhost:3000 (admin/admin)"

  # 2. Spring Boot
  info "clinic-api (Spring Boot :9090)"

  cd "$SCRIPT_DIR/clinic-api"
  if $IS_WINDOWS; then
    cmd //c mvnw.cmd spring-boot:run "-Dspring.output.ansi.enabled=NEVER" > "$LOG_DIR/clinic-api.log" 2>&1 &
  else
    ./mvnw spring-boot:run -Dspring.output.ansi.enabled=NEVER 2>&1 | log_with_ts "$LOG_DIR/clinic-api.log" &
  fi
  SPRING_PID=$!
  echo "$SPRING_PID" >> "$PID_FILE"
  cd "$SCRIPT_DIR"

  pending "Waiting for clinic-api on :9090 (up to 60s)..."
  SPRING_UP=false
  for i in $(seq 1 12); do
    if check_port 9090; then
      SPRING_UP=true
      break
    fi
    sleep 5
  done

  if $SPRING_UP; then
    ok "clinic-api is up → http://localhost:9090 (PID $SPRING_PID, logs → logs/clinic-api.log)"
  else
    err "clinic-api did not start — check logs/clinic-api.log"
    exit 1
  fi

  info "payer-api (Spring Boot :9095)"

  cd "$SCRIPT_DIR/payer-api"
  if $IS_WINDOWS; then
    cmd //c mvnw.cmd spring-boot:run "-Dspring.output.ansi.enabled=NEVER" > "$LOG_DIR/payer-api.log" 2>&1 &
  else
    ./mvnw spring-boot:run -Dspring.output.ansi.enabled=NEVER 2>&1 | log_with_ts "$LOG_DIR/payer-api.log" &
  fi
  PAYER_API_PID=$!
  echo "$PAYER_API_PID" >> "$PID_FILE"
  cd "$SCRIPT_DIR"

  pending "Waiting for payer-api on :9095 (up to 60s)..."
  PAYER_API_UP=false
  for i in $(seq 1 12); do
    if check_port 9095; then
      PAYER_API_UP=true
      break
    fi
    sleep 5
  done

  if $PAYER_API_UP; then
    ok "payer-api is up → http://localhost:9095 (PID $PAYER_API_PID, logs → logs/payer-api.log)"
  else
    err "payer-api did not start — check logs/payer-api.log"
    exit 1
  fi

  # 3. Frontend
  info "Frontend"

  cd "$SCRIPT_DIR/care-platform"

  NO_COLOR=1 npx nx serve clinician-app --port=4200 2>&1 | log_with_ts "$LOG_DIR/clinician-app.log" &
  CLINICIAN_PID=$!
  echo "$CLINICIAN_PID" >> "$PID_FILE"
  ok "clinician-app starting → http://localhost:4200 (PID $CLINICIAN_PID, logs → logs/clinician-app.log)"

  NO_COLOR=1 npx nx serve patient-app --port=4300 2>&1 | log_with_ts "$LOG_DIR/patient-app.log" &
  PATIENT_PID=$!
  echo "$PATIENT_PID" >> "$PID_FILE"
  ok "patient-app starting  → http://localhost:4300 (PID $PATIENT_PID, logs → logs/patient-app.log)"

  NO_COLOR=1 npx nx serve payer-app --port=4400 2>&1 | log_with_ts "$LOG_DIR/payer-app.log" &
  PAYER_APP_PID=$!
  echo "$PAYER_APP_PID" >> "$PID_FILE"
  ok "payer-app starting    → http://localhost:4400 (PID $PAYER_APP_PID, logs → logs/payer-app.log)"

  cd "$SCRIPT_DIR"

  # 4. Swagger UI
  info "Swagger UI for clinic-api and payer-api (:8082)"

  docker rm -f clinic-swagger-ui > /dev/null 2>&1 || true
  docker run --rm --name clinic-swagger-ui -p 8082:8080 \
    -e 'URLS=[{"url":"/openapi.yaml","name":"Clinic API"},{"url":"/payer-openapi.yaml","name":"Payer API"}]' \
    -v "$SCRIPT_DIR/docs/openapi.yaml:/usr/share/nginx/html/openapi.yaml:ro" \
    -v "$SCRIPT_DIR/payer-api/openapi.yaml:/usr/share/nginx/html/payer-openapi.yaml:ro" \
    swaggerapi/swagger-ui 2>&1 | log_with_ts "$LOG_DIR/swagger.log" &
  SWAGGER_PID=$!
  echo "$SWAGGER_PID" >> "$PID_FILE"
  ok "Swagger UI starting → http://localhost:8082 (PID $SWAGGER_PID, logs → logs/swagger.log)"

  # A fresh payer database installs the IG packages and builds its terminology index.
  info "Payer HAPI FHIR (:8081)"
  wait_for_http "Payer HAPI" "http://localhost:8081/fhir/metadata" "http://localhost:8081/fhir" 120 \
    "docker compose -f infra/docker-compose.yml logs hapi-fhir-payer"

  echo ""
  echo -e "${BOLD}All services started.${NC}"
  echo ""
  echo -e "  ${CYAN}Frontend${NC}"
  echo -e "    clinician-app → http://localhost:4200"
  echo -e "    patient-app   → http://localhost:4300"
  echo -e "    payer-app     → http://localhost:4400"
  echo ""
  echo -e "  ${CYAN}Backend${NC}"
  echo -e "    clinic-api    → http://localhost:9090"
  echo -e "    payer-api     → http://localhost:9095"
  echo -e "    HAPI FHIR     → http://localhost:8080/fhir"
  echo -e "    Payer HAPI    → http://localhost:8081/fhir"
  echo -e "    Postgres      → localhost:5432"
  echo ""
  echo -e "  ${CYAN}Utilities${NC}"
  echo -e "    Swagger UI    → http://localhost:8082 (Clinic API and Payer API)"
  echo -e "    Prometheus    → http://localhost:9091"
  echo -e "    Grafana       → http://localhost:3000 (admin/admin)"
  echo ""
  echo -e "Logs are in ${CYAN}./logs/${NC} — tail any service in a separate terminal:"
  echo -e "  tail -f logs/clinic-api.log"
  echo -e "  tail -f logs/payer-api.log"
  echo -e "  tail -f logs/clinician-app.log"
  echo -e "  tail -f logs/payer-app.log"
  echo -e "  docker compose -f infra/docker-compose.yml logs -f hapi-fhir"
  echo -e "  Inferno conformance: infra/inferno/README.md"
  echo ""
  echo -e "Press Ctrl+C to stop all services."

  # Sleep loop keeps the script alive so the trap can fire on Ctrl+C.
  # We can't rely on `wait $PID` because on Windows, npx spawns via a cmd.exe
  # wrapper whose PID exits immediately, orphaning the real node process.
  while true; do
    sleep 5
  done
}

# ── Command dispatch ──────────────────────────────────────────────────────────
CMD="${1:-restart}"

case "$CMD" in
  start)
    if anything_running; then
      echo -e "${YELLOW}Services are already running.${NC} Use './dev.sh restart' to restart or './dev.sh stop' to stop."
      exit 1
    fi
    startup
    ;;
  stop)
    if anything_running; then
      teardown
    else
      echo -e "${YELLOW}Nothing is running.${NC}"
    fi
    ;;
  restart)
    if anything_running; then
      teardown
    fi
    startup
    ;;
  *)
    echo -e "Usage: ${BOLD}./dev.sh${NC} [start|stop|restart]"
    echo -e "  start    — start all services (fails if already running)"
    echo -e "  stop     — stop all services"
    echo -e "  restart  — stop if running, then start  ${CYAN}(default)${NC}"
    exit 1
    ;;
esac
