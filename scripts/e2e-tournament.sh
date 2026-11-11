#!/usr/bin/env bash
#
# A tournament seed for the front's arena E2E — on top of
# scripts/e2e-accounts.sh's two players, on an ordinary throwaway stack
# (scripts/e2e-stack.sh up). One free public arena, created through the API by
# black the way a person would create it, two hours out: so the schedule has a
# row white did not make, and its page has a seat for white to take. Nothing is
# played and no money moves.
#
# Usage:
#   eval "$(scripts/e2e-tournament.sh)"
#
# Output (stdout, `export` lines only; progress goes to stderr):
#   E2E_TOURNAMENT_ID    the arena's id
#   E2E_TOURNAMENT_NAME  its name, which is how the schedule row is found
#
# Environment:
#   E2E_BLACK  from scripts/e2e-accounts.sh (required)
#   HTTP_URL   the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL       a psql that reads SQL on stdin, word-split, as in
#              scripts/e2e-accounts.sh; default
#              `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#
# Idempotent: an arena of this name that already exists is left alone and its
# id printed again. Only for scripts/e2e-stack.sh's database: it refuses one
# with more than the two players.
set -euo pipefail
# The helpers run inside $(...): without this, a die in a nested substitution
# ends only that subshell and the run carries on.
shopt -s inherit_errexit

HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
NAME="E2E Evening Arena"

read -ra PSQL_CMD <<< "$PSQL"

log() { printf '[e2e-tournament %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

: "${E2E_BLACK:?E2E_BLACK is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"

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

# Runs SQL from stdin with `-v name=value` pairs as arguments; prints the rows.
sql() {
    local vars=() pair
    for pair in "$@"; do vars+=(-v "$pair"); done
    "${PSQL_CMD[@]}" -q -v ON_ERROR_STOP=1 "${vars[@]}" || die "psql failed (PSQL=$PSQL)"
}

# Signs `email:password` in; prints the access token.
sign_in() {
    local entry="$1" payload status token
    payload="$(jq -nc --arg u "${entry%%:*}" --arg p "${entry#*:}" '{username: $u, password: $p}')"
    status="$(request POST /auth/login "" "$payload")"
    [[ "$status" == 200 ]] || unexpected "POST /auth/login ${entry%%:*}" "$status"
    token="$(jq -r '.accessToken // empty' "$BODY_FILE")"
    [[ -n "$token" ]] || unexpected "POST /auth/login ${entry%%:*} (no accessToken)" "$status"
    printf '%s' "$token"
}

# --- the stand ---------------------------------------------------------------
users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 2)) || die "this database has $users users; e2e-tournament seeds only a throwaway stack's two players"

# --- the arena ---------------------------------------------------------------
id="$(sql name="$NAME" <<'SQL'
SELECT id FROM tournaments WHERE name = :'name' ORDER BY created_at LIMIT 1;
SQL
)"

if [[ -n "$id" ]]; then
    log "\"$NAME\" exists: $id"
else
    token="$(sign_in "$E2E_BLACK")"

    # Two hours out: still SCHEDULED for the whole of a test, so joining it is
    # taking a seat and never being paired.
    starts_at=$(( ($(date +%s) + 2 * 3600) * 1000 ))
    payload="$(jq -nc --arg n "$NAME" --argjson s "$starts_at" '{
        name: $n,
        visibility: "PUBLIC",
        timeBaseMs: 180000,
        timeIncrementMs: 2000,
        startsAt: $s,
        durationMins: 60
    }')"

    status="$(request POST /tournaments "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /tournaments \"$NAME\"" "$status"
    id="$(jq -r '.id' "$BODY_FILE")"
    [[ -n "$id" && "$id" != null ]] || unexpected "POST /tournaments \"$NAME\" (no id)" "$status"
    log "\"$NAME\" created: $id"
fi

printf 'export E2E_TOURNAMENT_ID=%q\n' "$id"
printf 'export E2E_TOURNAMENT_NAME=%q\n' "$NAME"
