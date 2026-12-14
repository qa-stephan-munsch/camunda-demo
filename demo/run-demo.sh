#!/usr/bin/env bash
#
# Starts the Kafka document routing demo in one terminal:
# local Camunda cluster incl. connectors runtime (if needed), Kafka, Schema Registry and Kafka UI in
# Docker, build, the Avro schema of bmp-export registered, the services (document-service, bmp-export), and their coloured logs. Ctrl+C stops the
# services (the cluster and the Kafka containers keep running).
#
# Usage: demo/run-demo.sh [--no-build] [--verbose]
#   --no-build   start the jar from the last build (faster)
#   --verbose    show every log line, not only the demo's own output, warnings and errors
#
# Works with the bash 3.2 that ships with macOS.

set -euo pipefail

DEMO_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="$(cd "$DEMO_DIR/.." && pwd)"
LOG_DIR="$DEMO_DIR/logs"
VERSION="0.1.0-SNAPSHOT"
CAMUNDA_URL="http://localhost:8080"
CONNECTORS_URL="http://localhost:8086"
KAFKA_UI_URL="http://localhost:8090"
SCHEMA_REGISTRY_URL="http://localhost:8081"
STARTUP_TIMEOUT_SECONDS=120

# started in this order; document-service first, it deploys the process
SERVICES=(document-service bmp-export)
COLORS=(36 35)   # cyan, magenta

BUILD=true
VERBOSE=false
for arg in "$@"; do
  case "$arg" in
    --no-build) BUILD=false ;;
    --verbose) VERBOSE=true ;;
    -h|--help) sed -n '3,12p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown option: $arg (see --help)" >&2; exit 1 ;;
  esac
done

PIDS=()           # services and log pipelines, stopped on exit
SERVICE_PIDS=()   # services only, watched while the demo runs

info()  { printf '\033[1m▶ %s\033[0m\n' "$*"; }
fail()  { printf '\033[31m✖ %s\033[0m\n' "$*" >&2; exit 1; }

stop_services() {
  trap - EXIT INT TERM
  if [ ${#PIDS[@]} -gt 0 ]; then
    echo
    info "Stopping ${SERVICES[*]}"
    exec 2>/dev/null   # bash would report every stopped log pipeline as "Terminated"
    kill "${PIDS[@]}" 2>/dev/null || true
    # the log pipeline: $! only covers its last process, so stop all direct children
    pkill -P $$ 2>/dev/null || true
    wait 2>/dev/null || true
  fi
}
trap stop_services EXIT
trap 'exit 130' INT TERM

# --- Preconditions ------------------------------------------------------------

command -v java >/dev/null || fail "java not found (Java 21+ required)"
command -v curl >/dev/null || fail "curl not found"
command -v docker >/dev/null || fail "docker not found (Docker Desktop or Colima required)"
docker info >/dev/null 2>&1 || fail "Docker is not running"

# Docker Desktop brings the compose plugin; Homebrew installs the standalone docker-compose
if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
elif command -v docker-compose >/dev/null; then
  COMPOSE=(docker-compose)
else
  fail "Docker Compose not found (docker compose plugin or docker-compose)"
fi

# exactly the command this script uses to start a service, so greps or tails on the jar name don't match
for service in "${SERVICES[@]}"; do
  service_command="^java -jar .*/$service-$VERSION\.jar$"
  if pgrep -f "$service_command" >/dev/null; then
    fail "$service is already running: stop it first (pgrep -fl '$service_command')"
  fi
done

# --- Camunda cluster ----------------------------------------------------------

cluster_up() { [ "$(curl -s -o /dev/null -w '%{http_code}' "$CAMUNDA_URL/v2/topology")" = "200" ]; }
connectors_up() { [ "$(curl -s -o /dev/null -w '%{http_code}' "$CONNECTORS_URL/actuator/health")" = "200" ]; }

if cluster_up; then
  info "Camunda cluster is running at $CAMUNDA_URL"
else
  command -v c8ctl >/dev/null || fail "No cluster at $CAMUNDA_URL and c8ctl not found (npm install -g @camunda8/cli)"
  info "Starting local Camunda cluster (c8ctl cluster start, first run downloads it)"
  if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
    export JAVA_HOME="$(/usr/libexec/java_home)"
  fi
  c8ctl cluster start
  for _ in $(seq 1 60); do cluster_up && break; sleep 2; done
  cluster_up || fail "Cluster did not come up, see: c8ctl cluster logs"
fi

# the Kafka connectors of the process run in the connectors runtime that c8run starts next to the cluster
for _ in $(seq 1 60); do connectors_up && break; sleep 2; done
connectors_up || fail "Connectors runtime not reachable at $CONNECTORS_URL, see: c8ctl cluster logs"

# --- Kafka --------------------------------------------------------------------

info "Starting Kafka, Schema Registry and Kafka UI (${COMPOSE[*]} up, first run downloads the images)"
"${COMPOSE[@]}" -f "$DEMO_DIR/docker-compose.yml" up -d --wait || fail "Kafka did not start, see: ${COMPOSE[*]} -f demo/docker-compose.yml logs"

# --- Build --------------------------------------------------------------------

if $BUILD; then
  info "Building (./mvnw install -DskipTests)"
  (cd "$PROJECT_DIR" && ./mvnw -q install -DskipTests) || fail "Build failed"
fi

# --- Schema -------------------------------------------------------------------

# bmp-export never registers schemas itself (auto.register.schemas=false); in the target setup someone
# registers them in Kafbat UI or CI does. Here the Maven plugin does it, idempotently: an unchanged schema
# keeps its id, an incompatible change is rejected by the registry.
info "Registering the Avro schema documents-export-value at $SCHEMA_REGISTRY_URL"
(cd "$PROJECT_DIR" && ./mvnw -q -pl services/bmp-export schema-registry:register) \
  || fail "Registering the schema failed, see: ${COMPOSE[*]} -f demo/docker-compose.yml logs schema-registry"

# --- Start services -----------------------------------------------------------

mkdir -p "$LOG_DIR"

wait_until_started() {
  local service=$1 log=$2 pid=$3
  for _ in $(seq 1 "$STARTUP_TIMEOUT_SECONDS"); do
    grep -q "Started .*Application" "$log" 2>/dev/null && return 0
    if ! kill -0 "$pid" 2>/dev/null || grep -qE "APPLICATION FAILED TO START|Exception in thread \"main\"" "$log" 2>/dev/null; then
      tail -20 "$log" >&2
      fail "$service failed to start (full log: $log)"
    fi
    sleep 1
  done
  fail "$service did not start within ${STARTUP_TIMEOUT_SECONDS}s (log: $log)"
}

for service in "${SERVICES[@]}"; do
  jar="$PROJECT_DIR/services/$service/target/$service-$VERSION.jar"
  [ -f "$jar" ] || fail "$jar not found: run without --no-build"
  log="$LOG_DIR/$service.log"
  case "$service" in
    document-service) info "Starting $service (deploys document-routing, worker classify-document)" ;;
    bmp-export)       info "Starting $service (worker export-document, Avro to documents-export)" ;;
    *)                info "Starting $service" ;;
  esac
  java -jar "$jar" > "$log" 2>&1 &
  PIDS+=($!)
  SERVICE_PIDS+=($!)
  wait_until_started "$service" "$log" "$!"
done

# --- Log ----------------------------------------------------------------------

cat <<EOF

$(printf '\033[1;32m✔ Demo is running.\033[0m') Log: demo/logs  ·  Operate: $CAMUNDA_URL/operate (demo/demo)  ·  Kafka UI: $KAFKA_UI_URL

  Send a document from another terminal in the repository root (or produce one in Kafka UI, topic documents-in):
    demo/send-document.sh demo/samples/invoice.json
    demo/send-document.sh demo/samples/complaint.json

  Read the results in Kafka UI: Topics → documents-out → Messages (routing result)
                                and Topics → documents-export → Messages (Avro, decoded by Kafka UI).
  The schema: Kafka UI → Schema Registry → documents-export-value.

  Ctrl+C stops ${SERVICES[*]}.

EOF

# Turns "2026-10-26T13:46:55.873+01:00  INFO 123 --- [app] [thread] d.q.i.x.Logger  : message" into
# "[service] message"; without --verbose, only the demo's own loggers, warnings and errors pass.
format_log() {
  local name=$1 color=$2
  awk -v name="$name" -v color="$color" -v verbose="$VERBOSE" '
    {
      line = $0
      level = ""; logger = ""; msg = line
      if (match(line, /^[0-9T:.+-]+ +[A-Z]+ [0-9]+ --- \[[^]]*\] \[[^]]*\] [^ ]+ *: /)) {
        split(line, parts, " +")
        level = parts[2]
        msg = substr(line, RLENGTH + 1)
        head = substr(line, 1, RLENGTH)
        sub(/ *: $/, "", head)
        n = split(head, words, " +")
        logger = words[n]
      }
      own = (logger ~ /^d\.q\.i\./)
      problem = (level == "WARN" || level == "ERROR")
      if (verbose == "true" || own || problem) {
        prefix = sprintf("\033[%sm%-18s\033[0m", color, "[" name "]")
        if (problem) msg = "\033[31m" level " " msg "\033[0m"
        printf "%s %s\n", prefix, msg
        fflush()
      }
    }'
}

# start at the end of the file: startup lines were already checked above
i=0
for service in "${SERVICES[@]}"; do
  tail -n 0 -F "$LOG_DIR/$service.log" 2>/dev/null | format_log "$service" "${COLORS[$i]}" &
  PIDS+=($!)
  i=$((i + 1))
done

# Stay in the foreground until Ctrl+C or until a service dies.
while true; do
  i=0
  for pid in "${SERVICE_PIDS[@]}"; do
    if ! kill -0 "$pid" 2>/dev/null; then
      fail "${SERVICES[$i]} stopped unexpectedly, see demo/logs/${SERVICES[$i]}.log"
    fi
    i=$((i + 1))
  done
  sleep 2
done
