#!/usr/bin/env bash
#
# A throwaway backend for end-to-end runs: Postgres and Redis in two
# containers, the boot jar on the host, all on ports of their own so it can
# run next to the dev stack (8080/5432/6379) without touching it. The boot is
# the CI `e2e` job's (.github/workflows/tests.yml): the same generated secrets,
# the same environment, the same readiness wait; what differs is the ports,
# CORS for the web client and no SERVICE_ACCOUNTS (scripts/e2e-accounts.sh
# registers ordinary players instead — service accounts only play each other).
#
# Usage:
#   scripts/e2e-stack.sh up        # start (or keep) the stack, wait for readiness
#   scripts/e2e-stack.sh down      # kill the JVM, remove both containers
#   scripts/e2e-stack.sh status    # what is up
#
# Environment (all optional):
#   E2E_HTTP_PORT   backend port, default 18080
#   E2E_PG_PORT     Postgres port on the host, default 15432
#   E2E_REDIS_PORT  Redis port on the host, default 16379
#   E2E_STATE_DIR   PID, log and the JVM's working directory, default /tmp/pc2e-e2e
#   E2E_CONTAINERS  1 (default) runs pc2e-e2e-pg/pc2e-e2e-redis; 0 uses whatever
#                   already listens on E2E_PG_PORT/E2E_REDIS_PORT (CI service containers)
#   E2E_READY_TIMEOUT  seconds to wait for /actuator/health/readiness, default 180
#   JAR             the boot jar, default build/libs/playchess2earn-back-*-SNAPSHOT.jar
#   CORS_SUBDOMAINS origins allowed to call the API, default http://localhost:18090
#                   (the Patrol web app's port, clear of the dev proxy on :8090)
#   PG_IMAGE, REDIS_IMAGE  default the mirror.gcr.io copies of postgres:18-alpine, redis:8-alpine
#   E2E_MONEY_ENFORCE  true moves real money (MONEY_ENFORCE) — for a scenario that
#                   stakes it, like scripts/e2e-staked-series.sh; default false
#   E2E_FIRST_MOVE_TIMEOUT  each side's time for its first move
#                   (GAME_FIRST_MOVE_TIMEOUT), default PT30S as in production; the
#                   CI job boots with PT5S for e2e/rematch.js's third round
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

HTTP_PORT="${E2E_HTTP_PORT:-18080}"
PG_PORT="${E2E_PG_PORT:-15432}"
REDIS_PORT="${E2E_REDIS_PORT:-16379}"
# Absolute and symlink-free: app_pid compares it with /proc/<pid>/cwd, which
# always is, so a relative E2E_STATE_DIR would never recognise its own JVM.
STATE_DIR="$(realpath -m -- "${E2E_STATE_DIR:-/tmp/pc2e-e2e}")"
CONTAINERS="${E2E_CONTAINERS:-1}"
READY_TIMEOUT="${E2E_READY_TIMEOUT:-180}"
CORS="${CORS_SUBDOMAINS:-http://localhost:18090}"
# Google's pull-through mirror of Docker Hub: neither the Hub's nor ECR
# Public's anonymous limits, which the CI runners' shared addresses exhaust.
PG_IMAGE="${PG_IMAGE:-mirror.gcr.io/library/postgres:18-alpine}"
REDIS_IMAGE="${REDIS_IMAGE:-mirror.gcr.io/library/redis:8-alpine}"

# Fixed on purpose: `down` removes containers by these names, and the prefix is
# what keeps it away from the dev stack's.
PG_NAME=pc2e-e2e-pg
REDIS_NAME=pc2e-e2e-redis

[[ "$STATE_DIR" != / ]] || { echo "[e2e-stack] error: E2E_STATE_DIR must not be /" >&2; exit 1; }
RUN_DIR="$STATE_DIR/run"
PID_FILE="$STATE_DIR/app.pid"
LOG_FILE="$STATE_DIR/app.log"

log() { printf '[e2e-stack %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

# The JVM this state dir started, or nothing. A PID is only ours while the
# process behind it is a java whose working directory is RUN_DIR — a recycled
# PID must never be killed.
app_pid() {
    [[ -f "$PID_FILE" ]] || return 0
    local pid
    pid="$(cat "$PID_FILE")"
    [[ "$pid" =~ ^[0-9]+$ ]] || return 0
    kill -0 "$pid" 2>/dev/null || return 0
    [[ "$(readlink "/proc/$pid/cwd" 2>/dev/null)" == "$RUN_DIR" ]] || return 0
    tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null | grep -q -- '-jar' || return 0
    echo "$pid"
}

ready() {
    curl -fsS -m 2 "http://localhost:$HTTP_PORT/actuator/health/readiness" 2>/dev/null | grep -q '"status":"UP"'
}

port_busy() {
    (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null
}

container_state() {
    docker inspect -f '{{.State.Status}}' "$1" 2>/dev/null || true
}

find_jar() {
    if [[ -n "${JAR:-}" ]]; then
        [[ -f "$JAR" ]] || die "JAR=$JAR does not exist"
        realpath "$JAR"
        return
    fi
    local found=()
    for f in "$CHECKOUT"/build/libs/playchess2earn-back-*-SNAPSHOT.jar; do
        [[ -f "$f" && "$f" != *-plain.jar ]] && found+=("$f")
    done
    [[ ${#found[@]} -eq 1 ]] || die "expected one boot jar in build/libs, found ${#found[@]}; run ./gradlew bootJar or set JAR"
    echo "${found[0]}"
}

start_container() {
    local name="$1" port="$2" inner="$3" image="$4"
    shift 4
    case "$(container_state "$name")" in
        running)
            # Reused only when it is the one this script would have started:
            # same name on another port means someone else's container, and
            # the backend would boot against a port where nothing listens.
            local published
            published="$(docker port "$name" "$inner/tcp" 2> /dev/null | head -n 1)"
            [[ "$published" == "127.0.0.1:$port" ]] \
                || die "$name is running but publishes ${published:-nothing} for $inner, not 127.0.0.1:$port; remove it (docker rm -f $name) or run with its port"
            log "$name already running on :$port"
            return
            ;;
        "") ;;
        *) log "$name exists but is not running; recreating"; docker rm -f -v "$name" > /dev/null ;;
    esac
    port_busy "$port" && die "port $port is taken by something that is not $name; pick another (see the header)"
    log "starting $name on :$port"
    docker run -d --name "$name" -p "127.0.0.1:$port:$inner" "$@" "$image" > /dev/null
}

wait_for_postgres() {
    # Over TCP: the image's init server listens on the socket only, and a
    # socket answer during init is followed by a restart.
    for _ in $(seq 1 60); do
        if docker exec "$PG_NAME" pg_isready -q -h 127.0.0.1 -U postgres -d chess 2>/dev/null; then
            return
        fi
        sleep 1
    done
    docker logs --tail 50 "$PG_NAME" >&2 || true
    die "$PG_NAME not ready after 60s"
}

wait_for_redis() {
    for _ in $(seq 1 30); do
        [[ "$(docker exec "$REDIS_NAME" redis-cli ping 2>/dev/null)" == PONG ]] && return
        sleep 1
    done
    die "$REDIS_NAME not ready after 30s"
}

# The two files the context refuses to start without, generated fresh, as the
# CI job does: nothing here is a secret worth keeping.
generate_secrets() {
    (
        umask 077
        openssl rand -hex 32 > "$RUN_DIR/jwt.key"
        openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$RUN_DIR/gcp-key.pem" 2>/dev/null
        jq -n --arg key "$(cat "$RUN_DIR/gcp-key.pem")" '{
            type: "service_account",
            project_id: "pc2e-e2e",
            private_key_id: "e2e0000000000000000000000000000000000000",
            private_key: $key,
            client_email: "e2e@pc2e-e2e.iam.gserviceaccount.com",
            client_id: "000000000000000000000",
            token_uri: "https://oauth2.googleapis.com/token"
        }' > "$RUN_DIR/gcp.json"
    )
}

boot_jar() {
    local jar java
    jar="$(find_jar)"
    java="$(command -v java)" || die "no java on PATH"
    port_busy "$HTTP_PORT" && die "port $HTTP_PORT is taken; set E2E_HTTP_PORT"

    # An empty working directory: spring.config.import loads ./.env from it,
    # and the checkout's .env must not reach this JVM.
    rm -rf "$RUN_DIR"
    mkdir -p "$RUN_DIR"
    generate_secrets

    log "booting $(basename "$jar") on :$HTTP_PORT (log: $LOG_FILE)"
    # env -i: nothing from the caller's shell (a stray SPRING_* or
    # SERVICE_ACCOUNTS) reaches the context; the block is the CI job's.
    (
        cd "$RUN_DIR"
        exec setsid env -i \
            PATH="/usr/bin:/bin" HOME="$RUN_DIR" LANG=C.UTF-8 TZ=UTC \
            SERVER_PORT="$HTTP_PORT" \
            SPRING_DATASOURCE_URL="jdbc:postgresql://localhost:$PG_PORT/chess" \
            SPRING_DATASOURCE_USERNAME=postgres \
            SPRING_DATASOURCE_PASSWORD=postgres \
            SPRING_DATA_REDIS_HOST=localhost \
            SPRING_DATA_REDIS_PORT="$REDIS_PORT" \
            JWT_SECRET_KEY="$(cat "$RUN_DIR/jwt.key")" \
            SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_ID=e2e-client-id.apps.googleusercontent.com \
            LIVEKIT_URL=http://127.0.0.1:7880 \
            LIVEKIT_KEY=e2e \
            LIVEKIT_SECRET=e2e \
            GCP_CREDENTIALS_LOCATION="file:$RUN_DIR/gcp.json" \
            STOMP_RELAY_ENABLED=false \
            ANALYSIS_ENABLED=false \
            GEO_ENABLED=false \
            GORUSH_URL= \
            SPRING_MAIL_HOST= \
            CORS_SUBDOMAINS="$CORS" \
            MANAGEMENT_ENDPOINTS=health,info \
            MONEY_ENFORCE="${E2E_MONEY_ENFORCE:-false}" \
            GAME_FIRST_MOVE_TIMEOUT="${E2E_FIRST_MOVE_TIMEOUT:-PT30S}" \
            "$java" -jar "$jar" > "$LOG_FILE" 2>&1 < /dev/null
    ) &
    echo "$!" > "$PID_FILE"
}

wait_for_readiness() {
    local pid="$1" started
    started="$(date +%s)"
    for _ in $(seq 1 "$READY_TIMEOUT"); do
        if ready; then
            log "ready after $(( $(date +%s) - started ))s"
            return
        fi
        if ! kill -0 "$pid" 2>/dev/null; then
            tail -n 200 "$LOG_FILE" >&2 || true
            die "the application exited before it was ready"
        fi
        sleep 1
    done
    tail -n 200 "$LOG_FILE" >&2 || true
    die "not ready after ${READY_TIMEOUT}s (the JVM is left running; scripts/e2e-stack.sh down)"
}

cmd_up() {
    mkdir -p "$STATE_DIR"
    if [[ "$CONTAINERS" == 1 ]]; then
        start_container "$PG_NAME" "$PG_PORT" 5432 "$PG_IMAGE" \
            -e POSTGRES_DB=chess -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres
        start_container "$REDIS_NAME" "$REDIS_PORT" 6379 "$REDIS_IMAGE"
        wait_for_postgres
        wait_for_redis
    else
        port_busy "$PG_PORT" || die "E2E_CONTAINERS=0 but nothing listens on :$PG_PORT"
        port_busy "$REDIS_PORT" || die "E2E_CONTAINERS=0 but nothing listens on :$REDIS_PORT"
    fi

    local pid
    pid="$(app_pid)"
    if [[ -n "$pid" ]]; then
        log "the JVM is already running (pid $pid)"
    else
        boot_jar
        pid="$(cat "$PID_FILE")"
    fi
    wait_for_readiness "$pid"
    log "up: http://localhost:$HTTP_PORT (pid $pid, postgres :$PG_PORT, redis :$REDIS_PORT)"
}

cmd_down() {
    local pid
    pid="$(app_pid)"
    if [[ -n "$pid" ]]; then
        log "stopping the JVM (pid $pid)"
        kill "$pid"
        for _ in $(seq 1 30); do
            kill -0 "$pid" 2>/dev/null || break
            sleep 1
        done
        if kill -0 "$pid" 2>/dev/null; then
            log "still alive after 30s; SIGKILL"
            kill -9 "$pid" 2>/dev/null || true
        fi
    fi
    rm -f "$PID_FILE"
    if [[ "$CONTAINERS" == 1 ]]; then
        for name in "$PG_NAME" "$REDIS_NAME"; do
            if [[ -n "$(container_state "$name")" ]]; then
                log "removing $name"
                docker rm -f -v "$name" > /dev/null
            fi
        done
    fi
    log "down"
}

cmd_status() {
    local pid rc=0
    pid="$(app_pid)"
    if [[ -n "$pid" ]]; then
        if ready; then
            echo "backend   up     http://localhost:$HTTP_PORT (pid $pid, log $LOG_FILE)"
        else
            echo "backend   booting or unhealthy (pid $pid, log $LOG_FILE)"
            rc=1
        fi
    else
        echo "backend   down"
        rc=1
    fi
    if [[ "$CONTAINERS" == 1 ]]; then
        for name in "$PG_NAME" "$REDIS_NAME"; do
            local state
            state="$(container_state "$name")"
            printf '%-9s %s\n' "${name#pc2e-e2e-}" "${state:-absent}"
            [[ "$state" == running ]] || rc=1
        done
    fi
    return "$rc"
}

case "${1:-}" in
    up) cmd_up ;;
    down) cmd_down ;;
    status) cmd_status ;;
    -h|--help|help) sed -n '2,28p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' ;;
    *) echo "usage: $0 up|down|status" >&2; exit 2 ;;
esac
