#!/usr/bin/env bash
#
# A throwaway backend for end-to-end runs: Postgres and Redis in two
# containers, the boot jar on the host, all on ports of their own so it can
# run next to the dev stack (8080/5432/6379) without touching it. The boot is
# the CI `e2e` job's (.gitlab-ci.yml): the same generated secrets,
# the same environment, the same readiness wait; what differs is the ports,
# CORS for the web client and no SERVICE_ACCOUNTS (scripts/e2e-accounts.sh
# registers ordinary players instead — service accounts only play each other).
#
# Usage:
#   scripts/e2e-stack.sh up        # start (or keep) the stack, wait for readiness
#   scripts/e2e-stack.sh down      # kill the JVM, remove the containers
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
#   E2E_SPONSOR_ENFORCE  true lets brand money move too (SPONSOR_ENFORCE), ANDed
#                   with E2E_MONEY_ENFORCE as in production: a campaign launch
#                   holds its fee and missions, a mission pays from that hold —
#                   for scripts/e2e-sponsor.sh's missions, owner and campaign
#                   roles; default false
#   E2E_TOURNAMENT_PAID  true offers money tournaments (TOURNAMENT_PAID), ANDed
#                   with E2E_MONEY_ENFORCE as in production: an entry fee is
#                   escrowed and the prizes are paid; default false
#   (the house schedule of arenas, TOURNAMENT_PLATFORM_ENABLED, is always off
#   here: its organiser would be a third account in a database the seeds
#   expect to hold the two players, and its arenas rows no test asked for)
#   E2E_EMAIL_CONFIRMATION_REQUIRED  false lets an account be used straight
#                   after sign-up, with no confirmation link
#                   (EMAIL_CONFIRMATION_REQUIRED); default true as in
#                   production — the front's sign-up E2E boots with false
#   E2E_FIRST_MOVE_TIMEOUT  each side's time for its first move
#                   (GAME_FIRST_MOVE_TIMEOUT), default PT30S as in production; the
#                   CI job boots with PT5S for e2e/rematch.js's third round
#   E2E_CHAIN       anvil: a chain of its own as well (docs/e2e.md, "A wallet with
#                   a live chain") — pc2e-e2e-anvil, the mock USDC/USDT deployed
#                   from scripts/local-crypto/MockErc20.bin and the hot wallet
#                   minted 1,000,000 of each before the jar boots, the jar with
#                   ETH on that chain, one confirmation and the no-KYC allowance
#                   enforced; `up` then prints `export E2E_ETH_RPC_URL=…` on
#                   stdout. Default empty: no chain, ETH off. A running JVM is
#                   only kept by an `up` asking for the mode it was booted in
#   E2E_ANVIL_PORT  the chain's port on the host, default 18545 (the dev stack's
#                   Anvil keeps 8545)
#   E2E_KYC_ALLOWANCE_USD  the lifetime withdrawal allowance without KYC under
#                   E2E_CHAIN=anvil (KYC_ALLOWANCE_LIFETIME_USD), default 100
#   ANVIL_IMAGE     default ghcr.io/foundry-rs/foundry pinned by digest (1.7.1)
#   E2E_CONTAINER_MEMORY  the memory ceiling of each container, default 1g
#   ANVIL_MEMORY    the chain's own ceiling, default 1g
#
# The ceilings are for the stand's CI runner, which shares its host with the
# real site (EG-858): a job that timed out on 2026-11-25 left its stack running,
# and Anvil, which keeps every block it mines in memory, filled the host over
# sixteen hours and took the site down. A leftover stack now dies of its own
# ceiling instead; a test run needs a fraction of it.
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
CHAIN="${E2E_CHAIN:-}"
ANVIL_PORT="${E2E_ANVIL_PORT:-18545}"
KYC_ALLOWANCE_USD="${E2E_KYC_ALLOWANCE_USD:-100}"
# By digest, not the dev stack's `latest`: a pull must not change the EVM under
# a test between two runs. This one is the dev Anvil's of 2026-05-08.
CONTAINER_MEMORY="${E2E_CONTAINER_MEMORY:-1g}"
ANVIL_MEMORY="${ANVIL_MEMORY:-1g}"
ANVIL_IMAGE="${ANVIL_IMAGE:-ghcr.io/foundry-rs/foundry@sha256:8347b728d5d393dac1c018691b36f506d23b9dcd78341d40ea0fcb11c3a19cdd}"

# Fixed on purpose: `down` removes containers by these names, and the prefix is
# what keeps it away from the dev stack's.
PG_NAME=pc2e-e2e-pg
REDIS_NAME=pc2e-e2e-redis
ANVIL_NAME=pc2e-e2e-anvil

# Anvil's public defaults (scripts/local-crypto/README.md), nothing secret:
# account #0 of the well-known mnemonic deploys the mock tokens and is the hot
# wallet, and its first two contracts (nonces 0 and 1) land at the addresses
# application-dev.yml names too.
ANVIL_MNEMONIC="test test test test test test test test test test test junk"
HOT_WALLET=0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266
HOT_WALLET_KEY=0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80
USDC_CONTRACT=0x5FbDB2315678afecb367f032d93F642f64180aa3
USDT_CONTRACT=0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512
# 1,000,000 of each token, at the mocks' 6 decimals.
HOT_WALLET_MINT=1000000000000

[[ "$STATE_DIR" != / ]] || { echo "[e2e-stack] error: E2E_STATE_DIR must not be /" >&2; exit 1; }
RUN_DIR="$STATE_DIR/run"
PID_FILE="$STATE_DIR/app.pid"
LOG_FILE="$STATE_DIR/app.log"
# The chain mode the JVM was booted in (`anvil` or `none`).
CHAIN_FILE="$STATE_DIR/chain"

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

# start_container NAME PORT INNER IMAGE [docker run options…] [-- command…]
start_container() {
    local name="$1" port="$2" inner="$3" image="$4"
    shift 4
    local opts=() command=()
    while (( $# > 0 )); do
        if [[ "$1" == -- ]]; then
            shift
            command=("$@")
            break
        fi
        opts+=("$1")
        shift
    done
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
    # The default ceiling first: a --memory among the options comes later and wins.
    docker run -d --name "$name" --memory "$CONTAINER_MEMORY" -p "127.0.0.1:$port:$inner" "${opts[@]}" "$image" "${command[@]}" > /dev/null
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

# The mode asked for, and the one the running JVM was booted in. A JVM from
# before this file existed was booted with no chain.
wanted_chain() { echo "${CHAIN:-none}"; }
booted_chain() { cat "$CHAIN_FILE" 2>/dev/null || echo none; }

# cast from the chain's own image, so the host needs no Foundry. Options go
# before the rest: `send --create` takes everything after it as its own.
chain_cast() {
    local sub="$1"
    shift
    docker exec "$ANVIL_NAME" cast "$sub" --rpc-url http://127.0.0.1:8545 "$@"
}

start_chain() {
    # The tmpfs is the dev stack's: Anvil writes a state snapshot per block
    # to that directory once its in-memory window is full, and nothing ever
    # reads it back (docker-compose.override.yml).
    start_container "$ANVIL_NAME" "$ANVIL_PORT" 8545 "$ANVIL_IMAGE" \
        --entrypoint anvil --tmpfs /home/foundry/.foundry/anvil/tmp --memory "$ANVIL_MEMORY" \
        -- --host 0.0.0.0 --chain-id 31337 --block-time 1 --mnemonic "$ANVIL_MNEMONIC"
    for _ in $(seq 1 30); do
        chain_cast block-number > /dev/null 2>&1 && return
        sleep 1
    done
    docker logs --tail 50 "$ANVIL_NAME" >&2 || true
    die "$ANVIL_NAME not answering after 30s"
}

# Before the jar boots, on purpose: its sweeper sends from account #0 as well,
# and one transaction of its ahead of the deploys moves both tokens off the
# addresses the jar is given. The bytecode is committed, so no compiler runs.
# A chain that already carries both (the JVM died, the container was kept) is
# used as it is.
deploy_tokens() {
    # Into variables first: under `set -e` a failed assignment stops the
    # script, a failed substitution inside [[ ]] would read as code.
    local usdc_code usdt_code nonce bin
    usdc_code="$(chain_cast code "$USDC_CONTRACT")"
    usdt_code="$(chain_cast code "$USDT_CONTRACT")"
    if [[ "$usdc_code" != 0x && "$usdt_code" != 0x ]]; then
        log "the mock tokens are already on $ANVIL_NAME"
        return
    fi
    nonce="$(chain_cast nonce "$HOT_WALLET")"
    [[ "$nonce" == 0 ]] \
        || die "account #0 has already sent $nonce transaction(s) on $ANVIL_NAME, so the tokens cannot land at their addresses; scripts/e2e-stack.sh down, then up"
    bin="$(tr -d '[:space:]' < "$CHECKOUT/scripts/local-crypto/MockErc20.bin")"
    [[ "$bin" =~ ^0x[0-9a-fA-F]+$ ]] || die "scripts/local-crypto/MockErc20.bin is not one line of 0x-prefixed hex"
    deploy_token "$bin" "USD Coin" USDC
    deploy_token "$bin" "Tether USD" USDT
    local token code balance
    for token in "$USDC_CONTRACT" "$USDT_CONTRACT"; do
        code="$(chain_cast code "$token")"
        [[ "$code" != 0x ]] || die "no contract at $token after the deploys"
        chain_cast send --private-key "$HOT_WALLET_KEY" "$token" "mint(address,uint256)" "$HOT_WALLET" "$HOT_WALLET_MINT" > /dev/null
        balance="$(chain_cast call "$token" "balanceOf(address)(uint256)" "$HOT_WALLET" | awk '{ print $1 }')"
        [[ "$balance" == "$HOT_WALLET_MINT" ]] || die "the hot wallet holds $balance of $token after the mint, not $HOT_WALLET_MINT"
    done
    log "USDC $USDC_CONTRACT and USDT $USDT_CONTRACT deployed; the hot wallet $HOT_WALLET holds 1,000,000 of each"
}

deploy_token() {
    local bin="$1" name="$2" symbol="$3" args
    args="$(docker exec "$ANVIL_NAME" cast abi-encode "constructor(string,string)" "$name" "$symbol")"
    log "deploying $symbol"
    chain_cast send --private-key "$HOT_WALLET_KEY" --create "$bin${args#0x}" > /dev/null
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

    # Empty without a chain, so that boot's environment is the one it always
    # was. With one: ETH on the stand's Anvil, credited at one confirmation,
    # the withdrawal tick fast enough for a test to watch a request go from
    # approved to credited, no explorer link (there is no explorer), the
    # no-KYC allowance enforced, KYC files kept in a directory, and the two
    # withdrawal switches a test depends on said out loud: nothing
    # auto-approved, no e-mailed confirmation code.
    #
    # The payout-hold sweep runs hourly. No wallet test needs a timed hold,
    # and the sweep's backstop also releases a request waiting for the
    # identity check: at a few seconds it would release it whether the
    # approval's listener worked or not, and the KYC test would prove nothing.
    # Its boot-time run comes before any request waits.
    local chain_env=()
    if [[ "$CHAIN" == anvil ]]; then
        mkdir -m 700 "$RUN_DIR/private"
        chain_env=(
            CRYPTO_ETH_ENABLED=true
            CRYPTO_NETWORK_MODE=TESTNET
            ETH_RPC_URL="http://127.0.0.1:$ANVIL_PORT"
            ETH_CHAIN_ID=31337
            ETH_CONFIRMATIONS=1
            ETH_POLL_INTERVAL_SECONDS=1
            ETH_HOT_WALLET_ADDRESS="$HOT_WALLET"
            ETH_HOT_WALLET_PRIVATE_KEY="$HOT_WALLET_KEY"
            ETH_USDC_CONTRACT="$USDC_CONTRACT"
            ETH_USDT_CONTRACT="$USDT_CONTRACT"
            ETH_EXPLORER_TX_URL=
            CRYPTO_MASTER_MNEMONIC="$ANVIL_MNEMONIC"
            CRYPTO_WITHDRAWAL_CHECK_RATE_MS=2000
            CRYPTO_PAYOUT_HOLD_CHECK_RATE_MS=3600000
            CRYPTO_WITHDRAWAL_AUTO_APPROVE_USD=0
            CRYPTO_WITHDRAWAL_CONFIRMATION_ENABLED=false
            KYC_ALLOWANCE_ENFORCE=true
            KYC_ALLOWANCE_LIFETIME_USD="$KYC_ALLOWANCE_USD"
            # Not a secret: the E2E stack's own key for the approved document's
            # fingerprint, so an approval there is not answered 503 (EG-844).
            KYC_DOCUMENT_PEPPER=e2e-only-pepper
            PRIVATE_FILES_LOCAL_DIR="$RUN_DIR/private"
        )
    fi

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
            AUTH_RATE_LIMIT_ENABLED=false \
            ANALYSIS_ENABLED=false \
            GEO_ENABLED=false \
            GORUSH_URL= \
            SPRING_MAIL_HOST= \
            CORS_SUBDOMAINS="$CORS" \
            MANAGEMENT_ENDPOINTS=health,info \
            MONEY_ENFORCE="${E2E_MONEY_ENFORCE:-false}" \
            SPONSOR_ENFORCE="${E2E_SPONSOR_ENFORCE:-false}" \
            TOURNAMENT_PAID="${E2E_TOURNAMENT_PAID:-false}" \
            TOURNAMENT_PLATFORM_ENABLED=false \
            EMAIL_CONFIRMATION_REQUIRED="${E2E_EMAIL_CONFIRMATION_REQUIRED:-true}" \
            GAME_FIRST_MOVE_TIMEOUT="${E2E_FIRST_MOVE_TIMEOUT:-PT30S}" \
            "${chain_env[@]}" \
            "$java" -jar "$jar" > "$LOG_FILE" 2>&1 < /dev/null
    ) &
    echo "$!" > "$PID_FILE"
    wanted_chain > "$CHAIN_FILE"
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

# A running JVM is kept only in the mode it was booted in: one without ETH
# cannot be handed a chain, and one booted against a chain that is gone would
# meet a fresh one its database and nonces know nothing of.
check_running_chain() {
    local pid booted
    pid="$(app_pid)"
    [[ -n "$pid" ]] || return 0
    booted="$(booted_chain)"
    [[ "$booted" == "$(wanted_chain)" ]] \
        || die "the running JVM (pid $pid) was booted with chain mode '$booted', this up asks for '$(wanted_chain)' (E2E_CHAIN); scripts/e2e-stack.sh down first"
    if [[ "$booted" == anvil && "$(container_state "$ANVIL_NAME")" != running ]]; then
        die "the running JVM (pid $pid) was booted against $ANVIL_NAME, which is not running any more; scripts/e2e-stack.sh down first"
    fi
}

cmd_up() {
    case "$CHAIN" in
        ""|anvil) ;;
        *) die "E2E_CHAIN=$CHAIN: it takes anvil or nothing" ;;
    esac
    mkdir -p "$STATE_DIR"
    check_running_chain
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
    # Always a container of this script's, E2E_CONTAINERS or not: the tokens
    # are deployed through it.
    if [[ "$CHAIN" == anvil ]]; then
        start_chain
        deploy_tokens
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
    if [[ "$CHAIN" == anvil ]]; then
        log "up: http://localhost:$HTTP_PORT (pid $pid, postgres :$PG_PORT, redis :$REDIS_PORT, chain http://127.0.0.1:$ANVIL_PORT)"
        # The one line on stdout, for `eval "$(E2E_CHAIN=anvil scripts/e2e-stack.sh up)"`.
        echo "export E2E_ETH_RPC_URL=http://127.0.0.1:$ANVIL_PORT"
    else
        log "up: http://localhost:$HTTP_PORT (pid $pid, postgres :$PG_PORT, redis :$REDIS_PORT)"
    fi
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
    rm -f "$PID_FILE" "$CHAIN_FILE"
    if [[ "$CONTAINERS" == 1 ]]; then
        for name in "$PG_NAME" "$REDIS_NAME"; do
            if [[ -n "$(container_state "$name")" ]]; then
                log "removing $name"
                docker rm -f -v "$name" > /dev/null
            fi
        done
    fi
    # Whatever E2E_CHAIN says now and whichever run started it: a chain left
    # behind would be reused, tokens and spent nonces, under the next run's
    # fresh database.
    if [[ -n "$(container_state "$ANVIL_NAME")" ]]; then
        log "removing $ANVIL_NAME"
        docker rm -f -v "$ANVIL_NAME" > /dev/null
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
    # The mode the JVM was booted in, then the chain container whenever that
    # mode wants it or one is there anyway (left by an earlier run).
    local booted anvil_state published
    booted="$(booted_chain)"
    anvil_state="$(container_state "$ANVIL_NAME")"
    printf '%-9s %s\n' chain "$booted"
    if [[ "$booted" == anvil || -n "$anvil_state" ]]; then
        published="$(docker port "$ANVIL_NAME" 8545/tcp 2> /dev/null | head -n 1 || true)"
        printf '%-9s %s\n' anvil "${anvil_state:-absent}${published:+ http://$published}"
        [[ "$booted" != anvil || "$anvil_state" == running ]] || rc=1
    fi
    return "$rc"
}

case "${1:-}" in
    up) cmd_up ;;
    down) cmd_down ;;
    status) cmd_status ;;
    # The whole comment header: a fixed line range had cut its last knobs off.
    -h|--help|help) awk 'NR == 1 { next } /^#/ { sub(/^# ?/, ""); print; next } { exit }' "${BASH_SOURCE[0]}" ;;
    *) echo "usage: $0 up|down|status" >&2; exit 2 ;;
esac
