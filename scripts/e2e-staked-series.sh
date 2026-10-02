#!/usr/bin/env bash
#
# A staked series end to end, in one command: the throwaway stack with money
# enforcement on, two ordinary players funded (white $20, black $100),
# e2e/staked-rematch.js playing both sides of a $10 board for three rounds and a
# refused fourth, then what the database kept — each round's settlement on its
# own row (GR-SCORE-09) and the ledger's escrow rows — and the stack comes down.
#
# Usage:
#   scripts/e2e-staked-series.sh             # uses the jar in build/libs
#   scripts/e2e-staked-series.sh --build     # ./gradlew bootJar first
#   scripts/e2e-staked-series.sh --keep      # leave the stack up afterwards
#   scripts/e2e-staked-series.sh --no-stack  # a backend already running at HTTP_URL,
#                                            # booted with MONEY_ENFORCE=true (CI's e2e job)
#
# Environment: HTTP_URL (default http://localhost:18080), PSQL (as in
# scripts/e2e-accounts.sh; default: docker exec into pc2e-e2e-pg), and the
# E2E_*_EMAIL / E2E_*_NICKNAME overrides scripts/e2e-accounts.sh takes.
# WHITE_URL / BLACK_URL (and *_WS_URL) reach k6 as e2e/staked-rematch.js reads
# them; K6_NETWORK runs k6 in that Docker network instead of the host's — the
# two replicas of scripts/e2e-cluster.sh are reachable only from inside theirs.
#
# Needs Docker and Java 21 for the stack (and k6 on PATH, or Docker pulls
# grafana/k6:1.8.1). Exits 0 only when k6's checks and the database checks all
# pass.

set -euo pipefail

BACK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
K6_IMAGE=grafana/k6:1.8.1
HTTP_URL="${HTTP_URL:-http://localhost:18080}"
export HTTP_URL
read -ra PSQL_CMD <<< "${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
PSQL_CMD+=(-v ON_ERROR_STOP=1)

is_built=0
is_kept=0
is_stack=1

for arg in "$@"; do
    case "$arg" in
        --build) is_built=1 ;;
        --keep) is_kept=1 ;;
        --no-stack) is_stack=0 ;;
        -h | --help) sed -n '3,25p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) printf 'unknown option %s\n' "$arg" >&2; exit 2 ;;
    esac
done

log() { printf '[staked %s] %s\n' "$(date +%T)" "$*" >&2; }

cd "$BACK_DIR"

if ((is_built)); then
    log "building the backend jar"
    ./gradlew bootJar --offline --console=plain -q
fi

# shellcheck disable=SC2329 # invoked by the EXIT trap
cleanup() {
    if ((!is_stack)); then
        return
    elif ((is_kept)); then
        log "the stack stays up (stop it: scripts/e2e-stack.sh down)"
    else
        scripts/e2e-stack.sh down > /dev/null 2>&1 || true
    fi
}

trap cleanup EXIT

if ((is_stack)); then
    scripts/e2e-stack.sh down > /dev/null 2>&1 || true
    log "starting the stack with money enforcement on"
    E2E_MONEY_ENFORCE=true scripts/e2e-stack.sh up >&2
fi

eval "$(env -u GITHUB_ENV scripts/e2e-accounts.sh)"
scripts/e2e-fund.sh "$E2E_WHITE_NICKNAME=20" "$E2E_BLACK_NICKNAME=100"

run_log="$(mktemp)"
trap 'rm -f "$run_log"; cleanup' EXIT

log "playing the series"
set +e
if command -v k6 > /dev/null && [[ -z "${K6_NETWORK:-}" ]]; then
    k6 run --quiet e2e/staked-rematch.js 2>&1 | tee "$run_log" >&2
else
    docker run --rm -i --network "${K6_NETWORK:-host}" -e HTTP_URL -e E2E_WHITE -e E2E_BLACK \
        -e WHITE_URL -e BLACK_URL -e WHITE_WS_URL -e BLACK_WS_URL \
        "$K6_IMAGE" run --quiet - < e2e/staked-rematch.js 2>&1 | tee "$run_log" >&2
fi
k6_rc=${PIPESTATUS[0]}
set -e

game_id="$(grep -oE 'E2E_GAME_ID=[A-Za-z0-9_-]+' "$run_log" | head -n 1 | cut -d= -f2)"
[[ -n "$game_id" ]] || { log "FAILED: k6 never created the game (exit $k6_rc)"; exit 1; }

failed=0

# Each round with the player it seated at white: every rematch swaps the seats
# (EG-501), so black of round 1 has white in round 2 and resigns it there.
rounds="$(printf "SELECT number || ' ' || status || ' ' || coalesce(winner_side, '-') || ' ' || coalesce(white_player_nickname, '-') || ' ' || coalesce(stake_amount::text, '-') || ' ' || coalesce(rake_amount::text, '-') || ' ' || coalesce(settled::text, '-') FROM game_rounds WHERE game_id = '%s' ORDER BY number;\n" "$game_id" | "${PSQL_CMD[@]}")"
expected_rounds="$(printf '1 RESIGN BLACK %s 10.00 0.50 true\n2 RESIGN BLACK %s 10.00 0.50 true\n3 RESIGN BLACK %s 10.00 0.50 true' \
    "$E2E_WHITE_NICKNAME" "$E2E_BLACK_NICKNAME" "$E2E_WHITE_NICKNAME")"

log "rounds on record:"
printf '%s\n' "$rounds" | sed 's/^/    /' >&2

if [[ "$rounds" != "$expected_rounds" ]]; then
    log "FAILED: each round should keep what it settled for (GR-SCORE-09), in the seats it was played in (EG-501)"
    failed=1
fi

reserves="$(printf "SELECT count(*) FROM balance_transactions WHERE reference_type = 'LobbyGame' AND reference_id = '%s' AND type = 'GAME_RESERVE';\n" "$game_id" | "${PSQL_CMD[@]}")"
commissions="$(printf "SELECT count(*) FROM balance_transactions WHERE reference_type = 'LobbyGame' AND reference_id = '%s' AND type = 'COMMISSION';\n" "$game_id" | "${PSQL_CMD[@]}")"

log "escrow rows: $reserves (want 6, two per round), commission rows: $commissions (want 0)"

if [[ "$reserves" != "6" || "$commissions" != "0" ]]; then
    log "FAILED: the ledger should hold two reserves per round and no commission"
    failed=1
fi

if ((k6_rc == 0 && failed == 0)); then
    log "PASSED: game $game_id"
    exit 0
fi

log "FAILED: k6 exit $k6_rc, database checks $([[ $failed == 0 ]] && echo passed || echo failed)"
exit 1
