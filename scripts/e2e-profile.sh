#!/usr/bin/env bash
#
# A profile-zone seed for the front's friends and notification-centre E2E — on
# top of scripts/e2e-accounts.sh's two players, on an ordinary throwaway stack
# (scripts/e2e-stack.sh up). Nothing is played and no money moves: the whole
# seed is two friend requests through the public API, the way a person would
# send them, plus one `UPDATE` for the only thing an API cannot do.
#
#   friends        white and black are friends: white asked, black accepted.
#                  So white's Friends tab has a row to drive — Challenge,
#                  message, the title — and black's list has white in it.
#   notifications  the same, plus black follows white, and then the oldest of
#                  white's notifications is dated three days back — so the
#                  centre has a row under "Earlier" AND one under "Today",
#                  which is the whole point: one group proves nothing about
#                  the other. That date cannot be asked for over the API: the
#                  server stamps a notification when it writes it, which is
#                  the point of the stamp.
#
# White asks and black accepts, in that direction on purpose. Accepting a
# request deletes the addressee's own "sent you a friend request" notification
# — deliberately, so the bell card does not linger over a request that has been
# answered — so the other direction leaves white with a friendship and an empty
# inbox, and a seed that aged a row would be racing that deletion. The
# acceptance notification white gets instead is nobody's to delete.
#
# Usage:
#   eval "$(scripts/e2e-profile.sh friends)"
#   eval "$(scripts/e2e-profile.sh notifications)"
#
# Output (stdout, `export` lines only; progress goes to stderr):
#   E2E_PROFILE_ROLE    friends | notifications
#   E2E_PROFILE_FRIEND  black's nickname — the friend white's row is about
#   E2E_PROFILE_AGED    notifications only: how many days back the aged row is
#
# Environment:
#   E2E_WHITE, E2E_BLACK, E2E_WHITE_NICKNAME, E2E_BLACK_NICKNAME
#             from scripts/e2e-accounts.sh (required)
#   HTTP_URL  the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL      a psql that reads SQL on stdin, word-split, as in
#             scripts/e2e-accounts.sh; default
#             `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#
# Idempotent in the way that matters: a friendship that already exists is left
# alone rather than re-requested, and the ageing update is absolute, not
# relative, so a second run moves the same row to the same day. Only for
# scripts/e2e-stack.sh's database: it refuses one with more than the two
# players.
set -euo pipefail
# The helpers run inside $(...): without this, a die in a nested substitution
# ends only that subshell and the run carries on.
shopt -s inherit_errexit

HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
AGED_DAYS=3

read -ra PSQL_CMD <<< "$PSQL"

log() { printf '[e2e-profile %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

role="${1:-friends}"
[[ "$role" == friends || "$role" == notifications ]] \
    || die "usage: scripts/e2e-profile.sh friends|notifications"

: "${E2E_WHITE:?E2E_WHITE is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK:?E2E_BLACK is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_WHITE_NICKNAME:?E2E_WHITE_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK_NICKNAME:?E2E_BLACK_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"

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

# The id of the player with this nickname, straight out of the table: the
# friend endpoints are keyed by id and nothing public hands one out.
user_id() {
    local nickname="$1" id
    id="$(printf "SELECT id FROM users WHERE nickname = :'nick';\n" | sql "nick=$nickname")"
    [[ -n "$id" ]] || die "no user named $nickname"
    printf '%s' "$id"
}

# --- the stand ---------------------------------------------------------------
users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 2)) || die "this database has $users users; e2e-profile seeds only a throwaway stack's two players"

white_token="$(sign_in "$E2E_WHITE")"
black_token="$(sign_in "$E2E_BLACK")"

white_id="$(user_id "$E2E_WHITE_NICKNAME")"
black_id="$(user_id "$E2E_BLACK_NICKNAME")"

# --- the friendship ----------------------------------------------------------
status="$(request GET "/friends/$black_id/status" "$white_token")"
[[ "$status" == 200 ]] || unexpected "GET /friends/$black_id/status" "$status"
relation="$(jq -r '. // empty' "$BODY_FILE" | tr -d '"')"

if [[ "$relation" == FRIENDS ]]; then
    log "white and black are already friends; leaving it alone"
else
    # White asks and black accepts, so the notification white keeps is the
    # acceptance — see the note at the top of this file about which of the two
    # the server deletes.
    status="$(request POST "/friends/$black_id" "$white_token")"
    [[ "$status" == 200 || "$status" == 204 ]] \
        || unexpected "POST /friends/$black_id (white asks)" "$status"
    log "white asked black to be friends"

    status="$(request POST "/friends/$white_id/accept" "$black_token")"
    [[ "$status" == 200 || "$status" == 204 ]] \
        || unexpected "POST /friends/$white_id/accept (black accepts)" "$status"
    log "black accepted"
fi

# Read it back as the client will, rather than trusting the two writes.
status="$(request GET "/friends/$white_id" "$white_token")"
[[ "$status" == 200 ]] || unexpected "GET /friends/$white_id" "$status"
jq -e --arg nick "$E2E_BLACK_NICKNAME" 'any(.[]; .nickname == $nick)' "$BODY_FILE" > /dev/null \
    || die "black is not in white's friends list after seeding"
log "white's friends list has black in it"

# --- a second, recent notification ------------------------------------------
if [[ "$role" == notifications ]]; then
    # White needs two: the acceptance will be dated back, and something has to
    # be left under "Today" — a centre with one group proves nothing about the
    # other. A follow is the cheapest durable one there is, and nothing
    # deletes it.
    status="$(request POST "/follows/$white_id" "$black_token")"
    [[ "$status" == 200 || "$status" == 204 ]] \
        || unexpected "POST /follows/$white_id (black follows white)" "$status"
    log "black followed white"
fi

# --- the Earlier group -------------------------------------------------------
if [[ "$role" == notifications ]]; then
    # A notification is written by a listener after the friend request's own
    # transaction commits, so it is not there the instant the request returns.
    # Wait for it rather than assuming: the first run of this script failed
    # here, which is the system behaving correctly and the seed being hasty.
    for _ in $(seq 1 30); do
        count="$(printf "SELECT count(*) FROM notifications WHERE to_user_id = :'uid';\n" | sql "uid=$white_id")"
        ((count >= 2)) && break
        sleep 0.5
    done
    ((count >= 2)) || die "white has $count notification(s) after 15 s; two are needed, one for each group"
    log "white has $count notification(s)"

    # The one thing the API cannot be asked for: a notification is stamped when
    # the server writes it, so a row under "Earlier" has to be dated by hand.
    # Absolute rather than `created_at - interval`, so a second run leaves the
    # row on the same day instead of walking it further back.
    aged="$(sql "days=$AGED_DAYS" "uid=$white_id" <<'SQL'
UPDATE notifications
   SET created_at = now() - (:'days' || ' days')::interval
 WHERE id = (
     SELECT id FROM notifications
      WHERE to_user_id = :'uid'
      ORDER BY created_at ASC, id ASC
      LIMIT 1
 )
RETURNING id;
SQL
)"
    [[ -n "$aged" ]] || die "white has no notification to date back; did the friend request not arrive?"
    log "white's notification $aged is now $AGED_DAYS days old"
fi

# --- what the test reads -----------------------------------------------------
printf 'export E2E_PROFILE_ROLE=%q\n' "$role"
printf 'export E2E_PROFILE_FRIEND=%q\n' "$E2E_BLACK_NICKNAME"

if [[ "$role" == notifications ]]; then
    printf 'export E2E_PROFILE_AGED=%q\n' "$AGED_DAYS"
fi
