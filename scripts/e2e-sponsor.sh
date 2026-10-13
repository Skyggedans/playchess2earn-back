#!/usr/bin/env bash
#
# A verified brand with a person behind it, a perk and an event history, for
# the front's sponsor-page E2E — on top of scripts/e2e-accounts.sh's two
# players. Black runs the brand; white won its last event and, as `member`,
# also sits on its team.
#
# Through the public API wherever the API can do it, as black: a name on the
# profile, messages open to everyone, the brand registered, its perk and accent
# set, its tournaments created. By SQL what no endpoint does on a stack without
# a dev profile or an admin: verifying the brand (a human's job), moving an
# event into the past or into play, a prize pool (SPONSOR_ENFORCE is off, so the
# create zeroes the brand's contribution), a winner and white's avatar. The team
# membership is SQL too, though POST /brands/{slug}/members would add it: that
# also leaves white a "you were added" notification, one more thing on screen.
#
# What it seeds, black's brand "Nordwing E2E" (AVIATION_TRAVEL, VERIFIED,
# sponsoring for 200 days, perk NW-E2E15 for 30 days):
#   - upcoming: "Nordwing Weekly Arena #12", SCHEDULED, starts in two hours;
#   - past: "Nordwing Weekly Arena #11", COMPLETED three days ago, a $1,500.00
#     brand pool, white first (with an avatar), black second;
#   - live: "Nordwing Lunch Blitz", RUNNING since now, ends in 45 minutes, nobody
#     entered. Safe: the lifecycle tick cancels an underfilled event only when
#     it would start it (SCHEDULED at its start time); a RUNNING one is left
#     alone until its end and then finishes, and the arena pairs nobody out of
#     an empty field. Its original start-time check, two hours out, finds it
#     no longer SCHEDULED and does nothing.
#
# Idempotent on one stack: a brand or an event that already exists is reused
# and its SQL state written again, so the live event's clock restarts.
#
# Usage:
#   eval "$(scripts/e2e-sponsor.sh visitor)"   # white only visits the page
#   eval "$(scripts/e2e-sponsor.sh member)"    # white is on the team too, as FINANCE
#
# Output (stdout, `export` lines only; progress goes to stderr):
#   E2E_SPONSOR_SLUG, E2E_SPONSOR_NAME, E2E_SPONSOR_PERSON_NAME ("Maja
#   Lindqvist"), E2E_SPONSOR_PERK (the code), E2E_SPONSOR_UPCOMING,
#   E2E_SPONSOR_PAST, E2E_SPONSOR_LIVE (the event names) and
#   E2E_SPONSOR_WINNER_AVATAR (white's avatar URL).
#
# Environment:
#   E2E_BLACK, E2E_WHITE_NICKNAME, E2E_BLACK_NICKNAME   from scripts/e2e-accounts.sh (required)
#   HTTP_URL  the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL      a psql that reads SQL on stdin, word-split, as in scripts/e2e-accounts.sh;
#             default `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#   E2E_SPONSOR_WINNER_AVATAR  white's avatar, default https://avatars.e2e.invalid/winner.png —
#             a host that never resolves, so the client's fallback is what shows,
#             the same on every run and with no network
#
# Only for scripts/e2e-stack.sh's database: like scripts/e2e-fund.sh it refuses
# one with more than ten users.
set -euo pipefail
# The helpers run inside $(...): without this, a die in a nested substitution
# ends only that subshell and the run carries on.
shopt -s inherit_errexit

HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
WINNER_AVATAR="${E2E_SPONSOR_WINNER_AVATAR:-https://avatars.e2e.invalid/winner.png}"

read -ra PSQL_CMD <<< "$PSQL"

BRAND_NAME="Nordwing E2E"
FIRST_NAME="Maja"
LAST_NAME="Lindqvist"
PERK_CODE="NW-E2E15"
UPCOMING="Nordwing Weekly Arena #12"
PAST="Nordwing Weekly Arena #11"
LIVE="Nordwing Lunch Blitz"
# Brand money on the past event: a FREE event's pool is its sponsor_amount
# (TournamentPrizes.poolFor), its ladder sponsor_split — two places, for the
# two players who finished it, so the event page shows every place paid.
PAST_POOL="1500.00"
PAST_SPLIT="1000.00,500.00"

log() { printf '[e2e-sponsor %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

role="${1:-}"
[[ "$role" == visitor || "$role" == member ]] || die "usage: scripts/e2e-sponsor.sh visitor|member"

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

users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 10)) || die "this database has $users users; e2e-sponsor seeds only a throwaway stack's"

# Black signs in.
black_email="${E2E_BLACK%%:*}"
black_password="${E2E_BLACK#*:}"
payload="$(jq -nc --arg u "$black_email" --arg p "$black_password" '{username: $u, password: $p}')"
status="$(request POST /auth/login "" "$payload")"
[[ "$status" == 200 ]] || unexpected "POST /auth/login $black_email" "$status"
token="$(jq -r '.accessToken // empty' "$BODY_FILE")"
[[ -n "$token" ]] || unexpected "POST /auth/login $black_email (no accessToken)" "$status"
log "$E2E_BLACK_NICKNAME: signed in"

# A name on black's profile. PUT /user/@me writes the whole form, so the rest
# of it goes back as it is.
status="$(request GET /user/@me "$token")"
[[ "$status" == 200 ]] || unexpected "GET /user/@me" "$status"
black_id="$(jq -r '.id' "$BODY_FILE")"
payload="$(jq -c --arg f "$FIRST_NAME" --arg l "$LAST_NAME" \
    '{nickname, country, bio, firstName: $f, lastName: $l}' "$BODY_FILE")"
status="$(request PUT /user/@me "$token" "$payload")"
[[ "$status" == 200 ]] || unexpected "PUT /user/@me" "$status"
log "$E2E_BLACK_NICKNAME: named $FIRST_NAME $LAST_NAME"

# Messages from everyone: the brand page's "Message" button shows only then.
# The settings are saved whole, so they go back as read with the one change.
status="$(request GET /user/@me/settings "$token")"
[[ "$status" == 200 ]] || unexpected "GET /user/@me/settings" "$status"
payload="$(jq -c '.messagePolicy = "EVERYONE"' "$BODY_FILE")"
status="$(request PUT /user/@me/settings "$token" "$payload")"
[[ "$status" == 200 ]] || unexpected "PUT /user/@me/settings" "$status"
[[ "$(jq -r '.messagePolicy' "$BODY_FILE")" == EVERYONE ]] \
    || unexpected "PUT /user/@me/settings: messagePolicy did not stick" "$status"
log "$E2E_BLACK_NICKNAME: takes messages from everyone"

# The brand, black's own: found among black's brands, or registered. The slug
# is derived by the server (with a suffix on a collision), so it is read back.
status="$(request GET /brands "$token")"
[[ "$status" == 200 ]] || unexpected "GET /brands" "$status"
slug="$(jq -r --arg n "$BRAND_NAME" '[.[] | select(.name == $n)][0].slug // empty' "$BODY_FILE")"
if [[ -z "$slug" ]]; then
    payload="$(jq -nc --arg n "$BRAND_NAME" '{
        name: $n,
        category: "AVIATION_TRAVEL",
        about: "Nordic short-haul flights for people who play chess on the way. E2E fixture.",
        legalName: "Nordwing E2E AB",
        website: "https://nordwing.e2e.invalid",
        headquarters: "Stockholm, Sweden"
    }')"
    status="$(request POST /brands "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /brands" "$status"
    slug="$(jq -r '.slug' "$BODY_FILE")"
    log "registered $BRAND_NAME as /sponsors/$slug"
else
    log "$BRAND_NAME is already /sponsors/$slug"
fi

perk_until=$(( ($(date +%s) + 30 * 86400) * 1000 ))
payload="$(jq -nc --arg c "$PERK_CODE" --argjson u "$perk_until" '{
    perkCode: $c,
    perkDescription: "15% off any Nordwing flight booked by the end of the month",
    perkValidUntil: $u,
    accent: "#C9D645"
}')"
status="$(request PUT "/brands/$slug" "$token" "$payload")"
[[ "$status" == 200 ]] || unexpected "PUT /brands/$slug" "$status"
brand_id="$(jq -r '.id' "$BODY_FILE")"
log "$slug: perk $PERK_CODE until $(date -d "@$((perk_until / 1000))" +%F)"

# Verified by hand, as a human at PlayChess2Earn would: only a VERIFIED brand
# renders publicly and may put its name on a tournament — so before the events.
verified="$(sql slug="$slug" <<'SQL'
UPDATE sponsors
SET status = 'VERIFIED', verified_at = now(), sponsor_since = now() - interval '200 days', updated_at = now()
WHERE slug = :'slug'
RETURNING status;
SQL
)"
[[ "$verified" == VERIFIED ]] || die "no brand $slug to verify"
log "$slug: verified, sponsoring for 200 days"

# One of the brand's public events, by name: found, or created through the API
# with the brand on it. Prints its id.
ensure_event() {
    local name="$1" id
    id="$(sql sponsor="$brand_id" name="$name" <<'SQL'
SELECT id FROM tournaments WHERE sponsor_id = :sponsor AND name = :'name' ORDER BY created_at LIMIT 1;
SQL
)"
    if [[ -n "$id" ]]; then
        log "\"$name\" exists: $id"
        printf '%s' "$id"
        return
    fi

    local starts_at=$(( ($(date +%s) + 2 * 3600) * 1000 ))
    local payload
    payload="$(jq -nc --arg n "$name" --argjson s "$starts_at" --argjson b "$brand_id" '{
        name: $n,
        visibility: "PUBLIC",
        timeBaseMs: 180000,
        timeIncrementMs: 2000,
        startsAt: $s,
        durationMins: 60,
        sponsorId: $b
    }')"
    status="$(request POST /tournaments "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /tournaments \"$name\"" "$status"
    id="$(jq -r '.id' "$BODY_FILE")"
    log "\"$name\" created: $id"
    printf '%s' "$id"
}

upcoming_id="$(ensure_event "$UPCOMING")"
past_id="$(ensure_event "$PAST")"
live_id="$(ensure_event "$LIVE")"

# The upcoming one keeps its clock; written again only so a re-run that finds
# it already started puts it back two hours out.
sql id="$upcoming_id" > /dev/null <<'SQL'
UPDATE tournaments
SET status = 'SCHEDULED', starts_at = now() + interval '2 hours', ends_at = now() + interval '3 hours',
    duration_mins = 60, started_at = NULL, finished_at = NULL, updated_at = now()
WHERE id = :'id' AND (status <> 'SCHEDULED' OR starts_at < now() + interval '10 minutes');
SQL

# The past one: three days ago, settled, white first and black second, and a
# brand pool big enough for the thousands separator to show.
sql id="$past_id" pool="$PAST_POOL" split="$PAST_SPLIT" black="$black_id" \
    white="$E2E_WHITE_NICKNAME" blacknick="$E2E_BLACK_NICKNAME" avatar="$WINNER_AVATAR" > /dev/null <<'SQL'
BEGIN;
UPDATE tournaments
SET status = 'COMPLETED',
    starts_at = date_trunc('hour', now()) - interval '3 days',
    ends_at = date_trunc('hour', now()) - interval '3 days' + interval '60 minutes',
    started_at = date_trunc('hour', now()) - interval '3 days',
    finished_at = date_trunc('hour', now()) - interval '3 days' + interval '63 minutes',
    settled_at = date_trunc('hour', now()) - interval '3 days' + interval '63 minutes',
    late_join_until = NULL,
    sponsor_amount = :pool,
    sponsor_split = :'split',
    sponsor_funder_user_id = :black,
    pot = :pool,
    updated_at = now()
WHERE id = :'id';
INSERT INTO tournament_players (id, tournament_id, user_id, status, seed_rating, points, games_played,
                                wins, draws, losses, streak_wins, on_fire, white_count, opponent_rating_sum,
                                performance_sum, place, prize, entry_paid, joined_at, created_at, updated_at)
SELECT nextval('tournament_players_seq'), :'id', u.id, 'REGISTERED', 1500, s.points, s.games,
       s.wins, 0, s.losses, 0, false, 2, 4500, 4500, s.place, s.prize, 0,
       date_trunc('hour', now()) - interval '3 days' - interval '10 minutes', now(), now()
FROM (VALUES (:'white', 1, 6, 3, 3, 0, 1000.00), (:'blacknick', 2, 2, 3, 1, 2, 500.00))
    AS s(nickname, place, points, games, wins, losses, prize)
JOIN users u ON u.nickname = s.nickname
ON CONFLICT (tournament_id, user_id) DO NOTHING;
UPDATE tournament_players p
SET place = s.place, prize = s.prize
FROM (VALUES (:'white', 1, 1000.00), (:'blacknick', 2, 500.00)) AS s(nickname, place, prize)
JOIN users u ON u.nickname = s.nickname
WHERE p.tournament_id = :'id' AND p.user_id = u.id;
UPDATE users SET avatar_url = :'avatar' WHERE nickname = :'white';
COMMIT;
SQL
winner="$(sql id="$past_id" <<'SQL'
SELECT u.nickname FROM tournament_players p JOIN users u ON u.id = p.user_id
WHERE p.tournament_id = :'id' AND p.place = 1;
SQL
)"
[[ "$winner" == "$E2E_WHITE_NICKNAME" ]] || die "\"$PAST\" was won by '$winner', not $E2E_WHITE_NICKNAME"
log "\"$PAST\": completed three days ago, won by $winner, pool $PAST_POOL"

# The live one: in play since now, for 45 minutes, nobody in it (see the header
# for why the lifecycle tick leaves it alone).
sql id="$live_id" > /dev/null <<'SQL'
DELETE FROM tournament_players WHERE tournament_id = :'id';
UPDATE tournaments
SET status = 'RUNNING', starts_at = now(), started_at = now(), ends_at = now() + interval '45 minutes',
    duration_mins = 45, late_join_until = NULL, finished_at = NULL, updated_at = now()
WHERE id = :'id';
SQL
log "\"$LIVE\": running for 45 minutes"

# White on the team, as an accepted FINANCE member who does not hold the
# budget. The id comes from Hibernate's pooled sequence; it is moved past the
# table first (it has been behind before), never backwards, so the
# application's own block of ids is never handed out twice.
if [[ "$role" == member ]]; then
    member="$(sql sponsor="$brand_id" white="$E2E_WHITE_NICKNAME" black="$black_id" <<'SQL'
SELECT setval('sponsor_members_seq',
              greatest((SELECT coalesce(max(id), 1) FROM sponsor_members),
                       (SELECT last_value FROM sponsor_members_seq)));
INSERT INTO sponsor_members (id, sponsor_id, user_id, role, is_billing, invited_by_user_id, accepted_at,
                             created_at, updated_at)
SELECT nextval('sponsor_members_seq'), :sponsor, u.id, 'FINANCE', false, :black, now(), now(), now()
FROM users u WHERE u.nickname = :'white'
ON CONFLICT (sponsor_id, user_id) DO UPDATE SET role = 'FINANCE', is_billing = false;
SELECT m.role FROM sponsor_members m JOIN users u ON u.id = m.user_id
WHERE m.sponsor_id = :sponsor AND u.nickname = :'white';
SQL
)"
    [[ "$(printf '%s\n' "$member" | tail -n 1)" == FINANCE ]] || die "white is not on $slug's team: $member"
    log "$E2E_WHITE_NICKNAME: on $slug's team as FINANCE"
fi

# Read back as a visitor sees it.
status="$(request GET "/sponsors/$slug")"
[[ "$status" == 200 ]] || unexpected "GET /sponsors/$slug" "$status"
jq -e --arg u "$UPCOMING" --arg p "$PAST" --arg l "$LIVE" --arg w "$E2E_WHITE_NICKNAME" '
    .verified and .person.acceptsMessages
    and ([.upcoming[].name] | index($u)) != null
    and ([.live[].name] | index($l)) != null
    and ([.past[] | select(.name == $p and .winnerNickname == $w)] | length) == 1
' "$BODY_FILE" > /dev/null || unexpected "GET /sponsors/$slug does not show the seed" "$status"
name="$(jq -r '.name' "$BODY_FILE")"
person="$(jq -r '.person.name' "$BODY_FILE")"
log "/sponsors/$slug reads back: $name, $person, upcoming/live/past as seeded"

for pair in \
    "E2E_SPONSOR_SLUG=$slug" \
    "E2E_SPONSOR_NAME=$name" \
    "E2E_SPONSOR_PERSON_NAME=$person" \
    "E2E_SPONSOR_PERK=$PERK_CODE" \
    "E2E_SPONSOR_UPCOMING=$UPCOMING" \
    "E2E_SPONSOR_PAST=$PAST" \
    "E2E_SPONSOR_LIVE=$LIVE" \
    "E2E_SPONSOR_WINNER_AVATAR=$WINNER_AVATAR"; do
    printf 'export %s=%q\n' "${pair%%=*}" "${pair#*=}"
done
