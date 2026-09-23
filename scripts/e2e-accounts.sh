#!/usr/bin/env bash
#
# Two ordinary players for an end-to-end run — white and black — registered
# through the public API the way a person would be, with no backend change:
# sign up, read the e-mail confirmation token out of Postgres (the mail itself
# goes nowhere), follow the link, sign in, finish onboarding. Ordinary, not
# SERVICE_ACCOUNTS: a service account plays only other service accounts, so a
# real client could never sit down against one.
#
# Idempotent: an e-mail that is already registered is signed in (and confirmed
# first if a token is still waiting), and onboarding completes again harmlessly.
#
# Usage:
#   eval "$(scripts/e2e-accounts.sh)"      # locally: prints `export` lines
#   scripts/e2e-accounts.sh                 # in Actions: appends to $GITHUB_ENV
#
# Output: E2E_WHITE and E2E_BLACK (`email:password`, what e2e/black.js reads),
# E2E_WHITE_NICKNAME and E2E_BLACK_NICKNAME. Progress goes to stderr.
#
# Environment (all optional):
#   HTTP_URL             the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL                 a psql that reads SQL on stdin, word-split; default
#                        `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#                        (CI: `psql -h localhost -U postgres -d chess -tA` with PGPASSWORD)
#   E2E_WHITE_EMAIL      default e2e-white@ci.invalid
#   E2E_WHITE_NICKNAME   default e2eWhite
#   E2E_BLACK_EMAIL      default e2e-black@ci.invalid
#   E2E_BLACK_NICKNAME   default e2eBlack
#   E2E_PASSWORD         both players' password, default E2e-Play-9f2c1a7b
#                        (the policy: 8+, both cases, a digit or a symbol)
#   GITHUB_ENV           set by Actions; the variables go there instead of stdout
set -euo pipefail
# ensure_player runs inside $(...): without this, a die in a nested
# substitution (psql failing) ends only that subshell and the run carries on.
shopt -s inherit_errexit

HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
WHITE_EMAIL="${E2E_WHITE_EMAIL:-e2e-white@ci.invalid}"
WHITE_NICKNAME="${E2E_WHITE_NICKNAME:-e2eWhite}"
BLACK_EMAIL="${E2E_BLACK_EMAIL:-e2e-black@ci.invalid}"
BLACK_NICKNAME="${E2E_BLACK_NICKNAME:-e2eBlack}"
PASSWORD="${E2E_PASSWORD:-E2e-Play-9f2c1a7b}"

read -ra PSQL_CMD <<< "$PSQL"

log() { printf '[e2e-accounts %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

BODY_FILE="$(mktemp)"
trap 'rm -f "$BODY_FILE"' EXIT

# One request; prints the status, leaves the body in $BODY_FILE.
request() {
    local method="$1" path="$2" token="${3:-}" data="${4:-}"
    local args=(-sS -m 30 -o "$BODY_FILE" -w '%{http_code}' -X "$method")
    [[ -n "$token" ]] && args+=(-H "Authorization: Bearer $token")
    [[ -n "$data" ]] && args+=(-H 'Content-Type: application/json' --data "$data")
    # -w prints 000 when there was no answer at all.
    curl "${args[@]}" "$HTTP_URL$path" || true
}

unexpected() {
    die "$1: HTTP $2 $(head -c 2000 "$BODY_FILE")"
}

sql_literal() {
    printf "'%s'" "${1//\'/\'\'}"
}

# The newest unredeemed confirmation token for this address, or nothing.
confirm_token() {
    local email="$1"
    printf '%s\n' "SELECT t.token FROM tokens t JOIN users u ON u.id = t.user_id
        WHERE lower(u.email) = lower($(sql_literal "$email")) AND t.type = 'EMAIL_CONFIRM'
        ORDER BY t.expires_at DESC LIMIT 1;" \
        | "${PSQL_CMD[@]}" -v ON_ERROR_STOP=1 \
        || die "psql failed (PSQL=$PSQL)"
}

# Registers (or finds) one player; prints `nickname` on success.
ensure_player() {
    local email="$1" nickname="$2" status payload token access

    payload="$(jq -nc --arg e "$email" --arg n "$nickname" --arg p "$PASSWORD" \
        '{email: $e, nickname: $n, password: $p}')"
    status="$(request POST /auth/signup "" "$payload")"
    case "$status" in
        200|201) log "$email: signed up as $nickname" ;;
        409)
            grep -q EMAIL_TAKEN "$BODY_FILE" || unexpected "POST /auth/signup $email" "$status"
            log "$email: already registered"
            ;;
        *) unexpected "POST /auth/signup $email" "$status" ;;
    esac

    token="$(confirm_token "$email")" || exit 1
    token="${token//[[:space:]]/}"
    if [[ -n "$token" ]]; then
        status="$(request GET "/user/confirm?token=$token")"
        [[ "$status" == 200 ]] || unexpected "GET /user/confirm ($email)" "$status"
        log "$email: e-mail confirmed"
    fi

    payload="$(jq -nc --arg u "$email" --arg p "$PASSWORD" '{username: $u, password: $p}')"
    status="$(request POST /auth/login "" "$payload")"
    [[ "$status" == 200 ]] || unexpected "POST /auth/login $email" "$status"
    access="$(jq -r '.accessToken // empty' "$BODY_FILE")"
    [[ -n "$access" ]] || unexpected "POST /auth/login $email (no accessToken)" "$status"

    status="$(request POST /user/@me/onboarding/complete "$access" '{"recordCamera":false,"recordScreen":false}')"
    [[ "$status" == 200 ]] || unexpected "POST /user/@me/onboarding/complete ($email)" "$status"

    # What the client's router gates on, read back rather than assumed.
    status="$(request GET /user/@me "$access")"
    [[ "$status" == 200 ]] || unexpected "GET /user/@me ($email)" "$status"
    [[ "$(jq -r '.onboardingCompletedAt // empty' "$BODY_FILE")" != "" ]] \
        || unexpected "GET /user/@me ($email): onboardingCompletedAt is still null" "$status"
    local actual
    actual="$(jq -r '.nickname' "$BODY_FILE")"
    [[ "$actual" == "$nickname" ]] || log "$email: registered earlier as $actual, not $nickname; using $actual"
    log "$email: signed in, onboarding complete"
    printf '%s' "$actual"
}

white_nickname="$(ensure_player "$WHITE_EMAIL" "$WHITE_NICKNAME")"
black_nickname="$(ensure_player "$BLACK_EMAIL" "$BLACK_NICKNAME")"

vars=(
    "E2E_WHITE=$WHITE_EMAIL:$PASSWORD"
    "E2E_BLACK=$BLACK_EMAIL:$PASSWORD"
    "E2E_WHITE_NICKNAME=$white_nickname"
    "E2E_BLACK_NICKNAME=$black_nickname"
)

if [[ -n "${GITHUB_ENV:-}" ]]; then
    printf '%s\n' "${vars[@]}" >> "$GITHUB_ENV"
    log "wrote ${#vars[@]} variables to \$GITHUB_ENV"
else
    for v in "${vars[@]}"; do
        printf 'export %s=%q\n' "${v%%=*}" "${v#*=}"
    done
fi
