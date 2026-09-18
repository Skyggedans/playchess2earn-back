#!/usr/bin/env bash
#
# The deploy canary, by hand or from deploy.sh: plays one scripted game between
# the two service accounts against a running stack (scripts/canary.js, k6 in
# Docker) and exits non-zero when anything along the way does not happen —
# login, lobby, both STOMP sessions, three moves, a resignation, the frames
# back, the finished game on REST.
#
# Usage:
#   scripts/canary.sh                       # against https://$API_DOMAIN (.env, default api.playchess2earn.com)
#   scripts/canary.sh --base http://localhost:8080
#
# Credentials: SERVICE_ACCOUNTS from the environment or the host .env — the
# same `email:password,email:password` the backend provisions from — or
# TOKEN_A/TOKEN_B (access tokens; deploy.sh takes them before the maintenance
# wall goes up, since service accounts act behind the wall but nobody logs in
# behind it). Exit 2 when neither is set. K6_IMAGE overrides the pinned image.
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$CHECKOUT"

env_value() { [[ -f .env ]] && grep -E "^$1=" .env | tail -n1 | cut -d= -f2- | tr -d '"' || true; }

BASE=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --base) shift; BASE="${1:?--base needs a URL}" ;;
        -h|--help) sed -n '2,17p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "unknown option: $1" >&2; exit 2 ;;
    esac
    shift
done

if [[ -z "$BASE" ]]; then
    API_DOMAIN="${API_DOMAIN:-$(env_value API_DOMAIN)}"
    BASE="https://${API_DOMAIN:-api.playchess2earn.com}"
fi
BASE="${BASE%/}"

export SERVICE_ACCOUNTS="${SERVICE_ACCOUNTS:-$(env_value SERVICE_ACCOUNTS)}"
export TOKEN_A="${TOKEN_A:-}" TOKEN_B="${TOKEN_B:-}" TIMEOUT_MS="${TIMEOUT_MS:-45000}"

if [[ -z "$SERVICE_ACCOUNTS" && -z "$TOKEN_A" ]]; then
    echo "canary: no SERVICE_ACCOUNTS (in .env or the environment) and no TOKEN_A/TOKEN_B — nothing to play with" >&2
    exit 2
fi

export HTTP_URL="$BASE"
export WS_URL="${BASE/http/ws}/ws/websocket"

echo "canary: $HTTP_URL"
exec docker run --rm -i --network host \
    -e HTTP_URL -e WS_URL -e SERVICE_ACCOUNTS -e TOKEN_A -e TOKEN_B -e TIMEOUT_MS \
    "${K6_IMAGE:-grafana/k6:1.8.1}" run --quiet - < scripts/canary.js
