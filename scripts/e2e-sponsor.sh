#!/usr/bin/env bash
#
# A verified brand with a person behind it, a perk and an event history, for
# the front's sponsor E2E — on top of scripts/e2e-accounts.sh's two players.
# Black runs the brand; white won its last event, and the role word says what
# else white is to it and what else the brand has going on (EG-612).
#
# Through the public API wherever the API can do it, as black: a name on the
# profile, messages open to everyone, the brand registered, its perk and accent
# set, its tournaments created, its campaigns opened, given missions and
# launched, a quiz written and submitted. By SQL what no endpoint does on a
# stack without a dev profile or an admin: verifying the brand (a human's job),
# moving an event into the past or into play, a prize pool (with SPONSOR_ENFORCE
# off the create zeroes the brand's contribution), a winner and white's avatar,
# a role on the platform, and the few campaign facts below that only history
# could produce. Team seats are SQL too, though POST /brands/{slug}/members
# would add them: that also leaves white a "you were added" notification, one
# more thing on screen.
#
# What every role seeds, black's brand "Nordwing E2E" (AVIATION_TRAVEL,
# VERIFIED, sponsoring for 200 days, perk NW-E2E15 for 30 days, black its OWNER
# and billing member):
#   - upcoming: "Nordwing Weekly Arena #12", SCHEDULED, starts in two hours;
#   - past: "Nordwing Weekly Arena #11", COMPLETED and settled three days ago, a
#     $1,500.00 brand pool, white first (with an avatar), black second;
#   - live: "Nordwing Lunch Blitz", RUNNING since now, ends in 45 minutes, nobody
#     entered. Safe: the lifecycle tick cancels an underfilled event only when
#     it would start it (SCHEDULED at its start time); a RUNNING one is left
#     alone until its end and then finishes, and the arena pairs nobody out of
#     an empty field. Its original start-time check, two hours out, finds it
#     no longer SCHEDULED and does nothing.
#
# And per role (docs/superpowers/specs/2026-10-16-sponsor-zone-design.md,
# "E2E (Patrol web)"):
#   visitor   nothing more: white only visits the page.
#   member    white on the team as FINANCE.
#   missions  black funded $2,000; the campaign "Nordwing Puzzle Week" with the
#             past event in it, three missions bought — M1 PUZZLE_STREAK to two
#             days, $5 out of $100; M2 SOLVE_PUZZLE, $2 out of $300; M3
#             FINISH_EVENT on the past event, $5 out of $50; no reputation or
#             account-age floor on any — and launched. The past event goes in by
#             SQL at no boost: the add endpoint takes only SCHEDULED events, and
#             this one is over. Black then holds one PAID claim on M3, by SQL and
#             for display only (no money moves), so the past event's payout line
#             has something to say: that line counts event missions only. White's
#             puzzle day is cleared (no streak, nothing solved today), its puzzle
#             rating set to 2390, and two mate-in-one seed puzzles it never saw
#             moved to 2390 too. /puzzles/free draws from ±200 around the
#             player's rating, capped at 2400, which sits above the whole seed
#             bank: those two are all it can serve, and a test can solve
#             whichever comes up. White's first place on the past event, settled
#             and now a campaign event, is what offers it the media consents.
#   owner     white an OWNER, black still the billing one; black funded $1,000;
#             "Nordwing Autumn Cup" (one SOLVE_PUZZLE, $1 x 100) launched, which
#             holds $110 of black's (the $100 for missions and the 10% fee); the
#             draft "Nordwing Quiz Drive" with a BRAND_QUIZ mission, its codes
#             pasted, its quiz submitted and waiting for review.
#   campaign  white an OWNER; black, still the billing member, funded $5,000.
#             The test launches as white, and a launch holds the billing
#             member's balance whoever presses it, so black's money is the one
#             that has to be there; black also stays the brand page's person,
#             who is whoever bills. The draft "Nordwing Series E2E" on the
#             `series` package, $1,000 of prize boosts and $400 for one
#             SOLVE_PUZZLE mission — under the package's $2,500 floor on
#             purpose; and "Nordwing Juniors Open", SCHEDULED, created through
#             the API with `youth: true`, which that money mission keeps out of
#             the campaign. The upcoming event stays in no campaign.
#   admin     white an ADMIN (a user_roles row; roles are read from the database
#             on every request) and an ANALYST of Nordwing E2E; black's second
#             brand "Skyline E2E" registered and submitted for review; "Nordwing
#             Quiz Drive" as for owner.
#   packages  nothing more: white has no brand.
#
# missions, owner and campaign need the stack up with E2E_MONEY_ENFORCE=true and
# E2E_SPONSOR_ENFORCE=true (scripts/e2e-stack.sh): with either off a launch holds
# nothing, and the read-back says so and fails.
#
# Idempotent on one stack, a role at a time: a brand, an event, a campaign or a
# mission that already exists is found by name and reused, a launched campaign
# is not launched again, balances are topped up to their figure rather than
# added to, and the SQL state is written again (so the live event's clock
# restarts). The two puzzles are chosen again among those white never saw.
#
# Usage:
#   eval "$(scripts/e2e-sponsor.sh <role>)"
#   roles: visitor member missions owner campaign admin packages
#
# Output (stdout, `export` lines only; progress goes to stderr), every role:
#   E2E_SPONSOR_SLUG, E2E_SPONSOR_NAME, E2E_SPONSOR_PERSON_NAME ("Maja
#   Lindqvist"), E2E_SPONSOR_PERK (the code), E2E_SPONSOR_UPCOMING,
#   E2E_SPONSOR_PAST, E2E_SPONSOR_LIVE (the event names), their ids
#   E2E_SPONSOR_UPCOMING_ID, E2E_SPONSOR_PAST_ID, E2E_SPONSOR_LIVE_ID, and
#   E2E_SPONSOR_WINNER_AVATAR (white's avatar URL). Then by role:
#   missions  E2E_SPONSOR_CAMPAIGN, E2E_SPONSOR_CAMPAIGN_ID; the two puzzles as
#             E2E_SPONSOR_PUZZLE_{A,B}_FEN (what `current.fen` reads) and
#             E2E_SPONSOR_PUZZLE_{A,B}_UCI (the mating move); E2E_SPONSOR_REWARD
#             (M2's reward); E2E_SPONSOR_FUND_LEFT and E2E_SPONSOR_FUND_TOTAL,
#             what white's mission card meter reads once M2 is collected — it
#             sums each mission on the card once, M1's fund untouched by a
#             streak still short of its bar and M2's less one reward, out of
#             both budgets (M3 sits on the past event's card, not the live
#             one's); E2E_SPONSOR_PAST_PAID (the past event's paid total)
#   owner     E2E_SPONSOR_LAUNCHED, E2E_SPONSOR_LAUNCH_RESERVE (what the launch
#             held, as the brand's statement has it), E2E_SPONSOR_QUIZ_CAMPAIGN,
#             E2E_SPONSOR_QUIZ_CAMPAIGN_ID
#   campaign  E2E_SPONSOR_CAMPAIGN, E2E_SPONSOR_CAMPAIGN_ID,
#             E2E_SPONSOR_YOUTH_EVENT, E2E_SPONSOR_SERIES_MIN (the package floor)
#   admin     E2E_SPONSOR_PENDING_BRAND, E2E_SPONSOR_PENDING_SLUG,
#             E2E_SPONSOR_QUIZ_CAMPAIGN_ID, E2E_SPONSOR_QUIZ_TITLE
#
# Every role reads its seed back over the API — as a visitor, as black or as
# white, whoever the test will be — and fails loudly on anything amiss.
#
# Environment:
#   E2E_BLACK, E2E_WHITE_NICKNAME, E2E_BLACK_NICKNAME   from scripts/e2e-accounts.sh (required)
#   E2E_WHITE   from scripts/e2e-accounts.sh; required by every role but visitor and member
#   HTTP_URL  the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL      a psql that reads SQL on stdin, word-split, as in scripts/e2e-accounts.sh;
#             default `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`.
#             scripts/e2e-fund.sh, which the funding goes through, gets the same one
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

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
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

# missions
PUZZLE_CAMPAIGN="Nordwing Puzzle Week"
PUZZLE_CAMPAIGN_FUNDS="2000"
# M1 and M2 are what white's live-event card shows, M3 the past event's line.
M1_REWARD=5 M1_BUDGET=100 M1_THRESHOLD=2
M2_REWARD=2 M2_BUDGET=300
M3_REWARD=5 M3_BUDGET=50
# Inside the band around itself and above every seed puzzle (the bank tops out
# below 1,900): PuzzleProperties.ratingBand 200, maxRating 2400.
PUZZLE_RATING=2390
PUZZLE_BAND_LOW=2190
PUZZLE_BAND_HIGH=2400

# owner and admin
LAUNCHED="Nordwing Autumn Cup"
LAUNCHED_FUNDS="1000"
LAUNCHED_REWARD=1 LAUNCHED_BUDGET=100
QUIZ_CAMPAIGN="Nordwing Quiz Drive"
QUIZ_CAMPAIGN_BOOST=500
QUIZ_TITLE="Know your Nordwing routes"
QUIZ_CODES=(NW-QUIZ-E2E-01 NW-QUIZ-E2E-02 NW-QUIZ-E2E-03 NW-QUIZ-E2E-04 NW-QUIZ-E2E-05)
PENDING_BRAND="Skyline E2E"

# campaign
SERIES_CAMPAIGN="Nordwing Series E2E"
SERIES_FUNDS="5000"
SERIES_BOOST=1000
SERIES_MISSIONS=400 SERIES_REWARD=2
YOUTH_EVENT="Nordwing Juniors Open"

log() { printf '[e2e-sponsor %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

role="${1:-}"
case "$role" in
    visitor | member | missions | owner | campaign | admin | packages) ;;
    *) die "usage: scripts/e2e-sponsor.sh visitor|member|missions|owner|campaign|admin|packages (got '${role}')" ;;
esac

: "${E2E_BLACK:?E2E_BLACK is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_WHITE_NICKNAME:?E2E_WHITE_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK_NICKNAME:?E2E_BLACK_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
if [[ "$role" != visitor && "$role" != member ]]; then
    : "${E2E_WHITE:?E2E_WHITE is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
fi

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

# A GET that has to answer 200; the body stays in $BODY_FILE.
read_ok() {
    local path="$1" token="${2:-}" status
    status="$(request GET "$path" "$token")"
    [[ "$status" == 200 ]] || unexpected "GET $path" "$status"
}

# Fails the run unless the body in $BODY_FILE satisfies a jq filter. The
# arguments after the description go to jq as they are: `--arg`s, then the filter.
holds() {
    local what="$1"
    shift
    jq -e "$@" "$BODY_FILE" > /dev/null || die "$what: $(head -c 2000 "$BODY_FILE")"
}

# Runs SQL from stdin with `-v name=value` pairs as arguments; prints the rows.
sql() {
    local vars=() pair
    for pair in "$@"; do vars+=(-v "$pair"); done
    "${PSQL_CMD[@]}" -q -v ON_ERROR_STOP=1 "${vars[@]}" || die "psql failed (PSQL=$PSQL)"
}

# Signs in `email:password`; prints the access token.
sign_in() {
    local credentials="$1" payload status token
    payload="$(jq -nc --arg u "${credentials%%:*}" --arg p "${credentials#*:}" '{username: $u, password: $p}')"
    status="$(request POST /auth/login "" "$payload")"
    [[ "$status" == 200 ]] || unexpected "POST /auth/login ${credentials%%:*}" "$status"
    token="$(jq -r '.accessToken // empty' "$BODY_FILE")"
    [[ -n "$token" ]] || unexpected "POST /auth/login ${credentials%%:*} (no accessToken)" "$status"
    printf '%s' "$token"
}

users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 10)) || die "this database has $users users; e2e-sponsor seeds only a throwaway stack's"

# Black signs in.
token="$(sign_in "$E2E_BLACK")"
log "$E2E_BLACK_NICKNAME: signed in"

# A name on black's profile. PUT /user/@me writes the whole form, so the rest
# of it goes back as it is.
read_ok /user/@me "$token"
black_id="$(jq -r '.id' "$BODY_FILE")"
payload="$(jq -c --arg f "$FIRST_NAME" --arg l "$LAST_NAME" \
    '{nickname, country, bio, firstName: $f, lastName: $l}' "$BODY_FILE")"
status="$(request PUT /user/@me "$token" "$payload")"
[[ "$status" == 200 ]] || unexpected "PUT /user/@me" "$status"
log "$E2E_BLACK_NICKNAME: named $FIRST_NAME $LAST_NAME"

# Messages from everyone: the brand page's "Message" button shows only then.
# The settings are saved whole, so they go back as read with the one change.
read_ok /user/@me/settings "$token"
payload="$(jq -c '.messagePolicy = "EVERYONE"' "$BODY_FILE")"
status="$(request PUT /user/@me/settings "$token" "$payload")"
[[ "$status" == 200 ]] || unexpected "PUT /user/@me/settings" "$status"
[[ "$(jq -r '.messagePolicy' "$BODY_FILE")" == EVERYONE ]] \
    || unexpected "PUT /user/@me/settings: messagePolicy did not stick" "$status"
log "$E2E_BLACK_NICKNAME: takes messages from everyone"

# One of black's brands by name: found among black's brands, or registered.
# The slug is derived by the server (with a suffix on a collision), so it is
# read back. Prints the slug.
ensure_brand() {
    local name="$1" category="$2" about="$3" legal="$4" website="$5" hq="$6" found payload status
    read_ok /brands "$token"
    found="$(jq -r --arg n "$name" '[.[] | select(.name == $n)][0].slug // empty' "$BODY_FILE")"
    if [[ -n "$found" ]]; then
        log "$name is already /sponsors/$found"
        printf '%s' "$found"
        return
    fi
    payload="$(jq -nc --arg n "$name" --arg c "$category" --arg a "$about" --arg l "$legal" --arg w "$website" \
        --arg h "$hq" '{name: $n, category: $c, about: $a, legalName: $l, website: $w, headquarters: $h}')"
    status="$(request POST /brands "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /brands \"$name\"" "$status"
    found="$(jq -r '.slug' "$BODY_FILE")"
    log "registered $name as /sponsors/$found"
    printf '%s' "$found"
}

slug="$(ensure_brand "$BRAND_NAME" AVIATION_TRAVEL \
    "Nordic short-haul flights for people who play chess on the way. E2E fixture." \
    "Nordwing E2E AB" "https://nordwing.e2e.invalid" "Stockholm, Sweden")"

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
# with the brand on it, as black — a youth event when the second argument is
# `youth`. Prints its id.
ensure_event() {
    local name="$1" youth="${2:-}" id status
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
    payload="$(jq -nc --arg n "$name" --argjson s "$starts_at" --argjson b "$brand_id" \
        --argjson y "$([[ "$youth" == youth ]] && echo true || echo false)" '{
        name: $n,
        visibility: "PUBLIC",
        timeBaseMs: 180000,
        timeIncrementMs: 2000,
        startsAt: $s,
        durationMins: 60,
        sponsorId: $b,
        youth: $y
    }')"
    status="$(request POST /tournaments "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /tournaments \"$name\"" "$status"
    id="$(jq -r '.id' "$BODY_FILE")"
    log "\"$name\" created${youth:+ as a youth event}: $id"
    printf '%s' "$id"
}

# Keeps a SCHEDULED event [hours] out; written again only when a re-run finds
# it already started or about to, so its clock is otherwise left alone.
keep_scheduled() {
    sql id="$1" hours="$2" > /dev/null <<'SQL'
UPDATE tournaments
SET status = 'SCHEDULED', starts_at = now() + make_interval(hours => :hours),
    ends_at = now() + make_interval(hours => :hours) + interval '1 hour',
    duration_mins = 60, started_at = NULL, finished_at = NULL, updated_at = now()
WHERE id = :'id' AND (status <> 'SCHEDULED' OR starts_at < now() + interval '10 minutes');
SQL
}

upcoming_id="$(ensure_event "$UPCOMING")"
past_id="$(ensure_event "$PAST")"
live_id="$(ensure_event "$LIVE")"

keep_scheduled "$upcoming_id" 2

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

# --- what the roles share ----------------------------------------------------

exports=()
white_token=""

# White signs in, once.
white_signs_in() {
    [[ -z "$white_token" ]] || return 0
    white_token="$(sign_in "$E2E_WHITE")"
    log "$E2E_WHITE_NICKNAME: signed in"
}

# White on the team as [role], accepted, never holding the budget. The id comes
# from Hibernate's pooled sequence; it is moved past the table first (it has
# been behind before), never backwards, so the application's own block of ids
# is never handed out twice. Black holds the budget again if nobody does (a
# campaign run on this stack moved it to white): the base seed says black bills.
seat_white() {
    local seat="$1" seated
    seated="$(sql sponsor="$brand_id" white="$E2E_WHITE_NICKNAME" black="$black_id" seat="$seat" <<'SQL'
SELECT setval('sponsor_members_seq',
              greatest((SELECT coalesce(max(id), 1) FROM sponsor_members),
                       (SELECT last_value FROM sponsor_members_seq)));
INSERT INTO sponsor_members (id, sponsor_id, user_id, role, is_billing, invited_by_user_id, accepted_at,
                             created_at, updated_at)
SELECT nextval('sponsor_members_seq'), :sponsor, u.id, :'seat', false, :black, now(), now(), now()
FROM users u WHERE u.nickname = :'white'
ON CONFLICT (sponsor_id, user_id) DO UPDATE
SET role = EXCLUDED.role, is_billing = false, accepted_at = coalesce(sponsor_members.accepted_at, now());
UPDATE sponsor_members SET is_billing = true
WHERE sponsor_id = :sponsor AND user_id = :black
  AND NOT EXISTS (SELECT 1 FROM sponsor_members m WHERE m.sponsor_id = :sponsor AND m.is_billing);
SELECT m.role FROM sponsor_members m JOIN users u ON u.id = m.user_id
WHERE m.sponsor_id = :sponsor AND u.nickname = :'white' AND m.accepted_at IS NOT NULL;
SQL
)"
    [[ "$(printf '%s\n' "$seated" | tail -n 1)" == "$seat" ]] || die "white is not on $slug's team as $seat: $seated"
    log "$E2E_WHITE_NICKNAME: on $slug's team as $seat"
}

# [nickname]'s available balance brought up to [target] through
# scripts/e2e-fund.sh, never past it: a re-run does not pile money on.
top_up() {
    local nickname="$1" target="$2" short
    short="$(sql nick="$nickname" target="$target" <<'SQL'
SELECT greatest(:target - coalesce((SELECT b.available_amount FROM user_balances b JOIN users u ON u.id = b.user_id
                                    WHERE u.nickname = :'nick' AND b.currency = 'USD'), 0), 0)::numeric(19, 2);
SQL
)"
    if [[ "$short" == 0.00 ]]; then
        log "$nickname: already has $target available"
        return
    fi
    PSQL="$PSQL" "$SCRIPT_DIR/e2e-fund.sh" "$nickname=$short" >&2
}

# A campaign of the brand's by name: found, or opened as a draft by black with
# these budgets (and package). Prints its id.
ensure_campaign() {
    local name="$1" boost="$2" missions="$3" package="${4:-}" id payload status
    read_ok "/brands/$slug/campaigns" "$token"
    id="$(jq -r --arg n "$name" '[.[] | select(.name == $n)][0].id // empty' "$BODY_FILE")"
    if [[ -n "$id" ]]; then
        log "campaign \"$name\" exists: $id, $(jq -r --arg n "$name" '[.[] | select(.name == $n)][0].status' "$BODY_FILE")"
        printf '%s' "$id"
        return
    fi
    payload="$(jq -nc --arg n "$name" --argjson b "$boost" --argjson m "$missions" --arg p "$package" \
        '{name: $n, prizeBoostBudget: $b, missionBudget: $m} + (if $p == "" then {} else {packageId: $p} end)')"
    status="$(request POST "/brands/$slug/campaigns" "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /brands/$slug/campaigns \"$name\"" "$status"
    id="$(jq -r '.id' "$BODY_FILE")"
    log "campaign \"$name\" opened: $id"
    printf '%s' "$id"
}

campaign_status() {
    read_ok "/brands/$slug/campaigns/$1" "$token"
    jq -r '.status' "$BODY_FILE"
}

# One mission of a campaign by template (and event): found, or bought by black
# with no reputation or account-age floor while the campaign is a draft.
# Arguments: campaign id, template, event id or "", reward, budget, threshold,
# then the codes of a code mission. Prints its id.
ensure_mission() {
    local campaign="$1" template="$2" event="$3" reward="$4" budget="$5" threshold="$6" id payload status
    shift 6
    read_ok "/brands/$slug/campaigns/$campaign/missions" "$token"
    id="$(jq -r --arg t "$template" --arg e "$event" \
        '[.[] | select(.template == $t and (.tournamentId // "") == $e)][0].id // empty' "$BODY_FILE")"
    if [[ -n "$id" ]]; then
        log "campaign $campaign: $template mission exists: $id"
        printf '%s' "$id"
        return
    fi
    payload="$(jq -nc --arg t "$template" --arg e "$event" --argjson r "$reward" --argjson b "$budget" \
        --argjson h "$threshold" '{
        template: $t,
        tournamentId: (if $e == "" then null else $e end),
        rewardAmount: $r,
        totalBudget: $b,
        threshold: $h,
        minReputation: 0,
        minAccountAgeDays: 0,
        promoCodes: $ARGS.positional
    }' --args "$@")"
    status="$(request POST "/brands/$slug/campaigns/$campaign/missions" "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST campaign $campaign mission $template" "$status"
    id="$(jq -r '.id' "$BODY_FILE")"
    log "campaign $campaign: $template mission bought: $id"
    printf '%s' "$id"
}

# Launches a draft as black; a live one is left as it is.
launch() {
    local campaign="$1" status current
    current="$(campaign_status "$campaign")"
    if [[ "$current" != DRAFT ]]; then
        log "campaign $campaign: already launched"
        return
    fi
    status="$(request POST "/brands/$slug/campaigns/$campaign/launch" "$token")"
    [[ "$status" == 200 ]] || unexpected "POST /brands/$slug/campaigns/$campaign/launch" "$status"
    [[ "$(jq -r '.status' "$BODY_FILE")" == LIVE ]] || unexpected "campaign $campaign is not LIVE after its launch" "$status"
    log "campaign $campaign: launched"
}

# The draft "Nordwing Quiz Drive": a BRAND_QUIZ mission with its codes pasted
# and its quiz written and submitted, waiting for a reviewer. Sets
# quiz_campaign_id and quiz_mission_id.
seed_quiz_drive() {
    local quiz status payload
    quiz_campaign_id="$(ensure_campaign "$QUIZ_CAMPAIGN" "$QUIZ_CAMPAIGN_BOOST" 0)"
    # A code mission takes no reward or budget: its ceiling is the pool, and
    # the service stores zero for both whatever is sent. The request's
    # validation still wants at least 0.01 in each, so that goes.
    quiz_mission_id="$(ensure_mission "$quiz_campaign_id" BRAND_QUIZ "" 0.01 0.01 1 "${QUIZ_CODES[@]}")"

    read_ok "/brands/$slug/missions/$quiz_mission_id/quiz" "$token"
    quiz="$(jq -r '.status' "$BODY_FILE")"
    if [[ "$quiz" == DRAFT || "$quiz" == REJECTED ]]; then
        payload="$(jq -nc --arg t "$QUIZ_TITLE" '{
            title: $t,
            passScore: 2,
            questions: [
                {prompt: "Where does Nordwing fly from?", options: ["Stockholm", "Lisbon", "Athens"], correctIndex: 0},
                {prompt: "What does a Nordwing perk code take off?", options: ["A flight", "A hotel", "A car"], correctIndex: 0}
            ]
        }')"
        status="$(request PUT "/brands/$slug/missions/$quiz_mission_id/quiz" "$token" "$payload")"
        [[ "$status" == 200 ]] || unexpected "PUT /brands/$slug/missions/$quiz_mission_id/quiz" "$status"
        status="$(request POST "/brands/$slug/missions/$quiz_mission_id/quiz/submit" "$token")"
        [[ "$status" == 200 ]] || unexpected "POST /brands/$slug/missions/$quiz_mission_id/quiz/submit" "$status"
        log "\"$QUIZ_TITLE\": submitted for review"
    fi

    read_ok "/brands/$slug/missions/$quiz_mission_id/quiz" "$token"
    holds "the quiz of mission $quiz_mission_id is not waiting for review with its codes" \
        --arg t "$QUIZ_TITLE" --argjson n "${#QUIZ_CODES[@]}" \
        '.status == "PENDING_REVIEW" and .title == $t and .codesTotal == $n'
    read_ok "/brands/$slug/campaigns/$quiz_campaign_id" "$token"
    holds "\"$QUIZ_CAMPAIGN\" is not a draft held up by its quiz" \
        '.status == "DRAFT" and (.launchBlockers | index("QUIZ_NOT_REVIEWED")) != null'
    log "\"$QUIZ_CAMPAIGN\" ($quiz_campaign_id): its quiz waits for a reviewer"
}

# The one place the money flags show from outside: with either off, a draft's
# gate 5 reads MONEY_OFF and a launch holds nothing.
require_money_on() {
    local campaign="$1" want="$2"
    read_ok "/brands/$slug/campaigns/$campaign" "$token"
    holds "campaign $campaign: gate 5 is not $want — is the stack up with E2E_MONEY_ENFORCE=true and E2E_SPONSOR_ENFORCE=true?" \
        --arg w "$want" '[.checks[] | select(.gate == 5)][0].code == $w'
}

# --- per role ----------------------------------------------------------------

case "$role" in
    visitor | packages) ;;
    member) seat_white FINANCE ;;
    owner | campaign) seat_white OWNER ;;
    admin) seat_white ANALYST ;;
    missions) ;;
esac

if [[ "$role" == missions ]]; then
    campaign_id="$(ensure_campaign "$PUZZLE_CAMPAIGN" 0 $((M1_BUDGET + M2_BUDGET + M3_BUDGET)))"

    # The past event into the campaign, at no boost and with nothing escrowed,
    # as the add endpoint writes an event — which it would refuse here, since
    # it takes only SCHEDULED ones. Before the missions: FINISH_EVENT may only
    # name an event the campaign holds.
    attached="$(sql campaign="$campaign_id" id="$past_id" <<'SQL'
SELECT setval('sponsor_campaign_events_seq',
              greatest((SELECT coalesce(max(id), 1) FROM sponsor_campaign_events),
                       (SELECT last_value FROM sponsor_campaign_events_seq)));
INSERT INTO sponsor_campaign_events (id, campaign_id, tournament_id, boost, paid_amount, refunded_amount,
                                     created_at, updated_at)
VALUES (nextval('sponsor_campaign_events_seq'), :campaign, :'id', 0, 0, 0, now(), now())
ON CONFLICT (tournament_id) DO NOTHING;
SELECT campaign_id FROM sponsor_campaign_events WHERE tournament_id = :'id';
SQL
)"
    [[ "$(printf '%s\n' "$attached" | tail -n 1)" == "$campaign_id" ]] \
        || die "\"$PAST\" is in campaign $(printf '%s\n' "$attached" | tail -n 1), not $campaign_id"
    log "\"$PAST\": in \"$PUZZLE_CAMPAIGN\" at no boost"

    m1_id="$(ensure_mission "$campaign_id" PUZZLE_STREAK "" "$M1_REWARD" "$M1_BUDGET" "$M1_THRESHOLD")"
    m2_id="$(ensure_mission "$campaign_id" SOLVE_PUZZLE "" "$M2_REWARD" "$M2_BUDGET" 1)"
    m3_id="$(ensure_mission "$campaign_id" FINISH_EVENT "$past_id" "$M3_REWARD" "$M3_BUDGET" 1)"

    # Only before the launch: after it, topping up again would put back what
    # the launch holds.
    current="$(campaign_status "$campaign_id")"
    if [[ "$current" == DRAFT ]]; then
        top_up "$E2E_BLACK_NICKNAME" "$PUZZLE_CAMPAIGN_FUNDS"
    fi
    launch "$campaign_id"
    require_money_on "$campaign_id" ESCROW_HELD

    # Black collected M3 once, for the past event's payout line: a PAID claim
    # and the mission's `paid` to match, nothing more. No ledger row and no
    # change to the campaign's hold — nobody reads either for that line.
    paid="$(sql mission="$m3_id" black="$black_id" amount="$M3_REWARD" <<'SQL'
SELECT setval('sponsor_mission_claims_seq',
              greatest((SELECT coalesce(max(id), 1) FROM sponsor_mission_claims),
                       (SELECT last_value FROM sponsor_mission_claims_seq)));
INSERT INTO sponsor_mission_claims (id, mission_id, user_id, period, state, progress, amount,
                                    became_claimable_at, paid_at, created_at, updated_at)
VALUES (nextval('sponsor_mission_claims_seq'), :mission, :black, DATE '1970-01-01', 'PAID', 1, :amount,
        now(), now(), now(), now())
ON CONFLICT (mission_id, user_id, period) DO NOTHING;
UPDATE sponsor_missions m
SET paid = (SELECT coalesce(sum(c.amount), 0) FROM sponsor_mission_claims c
            WHERE c.mission_id = m.id AND c.state = 'PAID'),
    updated_at = now()
WHERE m.id = :mission
RETURNING m.paid;
SQL
)"
    log "M3 ($m3_id): $E2E_BLACK_NICKNAME paid, the mission's paid now $(printf '%s\n' "$paid" | tail -n 1)"

    # White's puzzle day cleared, its rating put where only the two pinned
    # puzzles are, and the two chosen among the mate-in-ones it never saw — on
    # a re-run after a test, the next ones along. Its own attempts are what
    # keep a puzzle from coming back (PuzzleSelector), so a puzzle pinned
    # before and since solved stays in the band and is never served.
    pinned="$(sql white="$E2E_WHITE_NICKNAME" rating="$PUZZLE_RATING" \
        low="$PUZZLE_BAND_LOW" high="$PUZZLE_BAND_HIGH" <<'SQL'
BEGIN;
DELETE FROM puzzle_stats WHERE user_id = (SELECT id FROM users WHERE nickname = :'white');
SELECT setval('puzzle_ratings_seq',
              greatest((SELECT coalesce(max(id), 1) FROM puzzle_ratings),
                       (SELECT last_value FROM puzzle_ratings_seq)));
INSERT INTO puzzle_ratings (id, user_id, rating, rd, volatility, puzzles_count, peak, created_at, updated_at)
SELECT nextval('puzzle_ratings_seq'), u.id, :rating, 350, 0.06, 0, :rating, now(), now()
FROM users u WHERE u.nickname = :'white'
ON CONFLICT (user_id) DO UPDATE SET rating = EXCLUDED.rating, peak = greatest(puzzle_ratings.peak, EXCLUDED.peak);
UPDATE puzzles SET rating = :rating, updated_at = now()
WHERE id IN (
    SELECT p.id FROM puzzles p
    WHERE p.enabled AND p.lichess_id LIKE 'seed%' AND p.ply_count = 1
      AND ' ' || p.themes || ' ' LIKE '% mateIn1 %'
      AND NOT EXISTS (SELECT 1 FROM puzzle_attempts a JOIN users u ON u.id = a.user_id
                      WHERE a.puzzle_id = p.id AND u.nickname = :'white')
    ORDER BY p.lichess_id
    LIMIT 2
);
COMMIT;
SELECT p.fen || '|' || p.solution_uci FROM puzzles p
WHERE p.enabled AND p.rating BETWEEN :low AND :high
  AND NOT EXISTS (SELECT 1 FROM puzzle_attempts a JOIN users u ON u.id = a.user_id
                  WHERE a.puzzle_id = p.id AND u.nickname = :'white')
ORDER BY p.lichess_id;
SQL
)"
    mapfile -t servable < <(printf '%s\n' "$pinned" | grep -F '|')
    ((${#servable[@]} == 2)) || die "/puzzles/free could serve white ${#servable[@]} puzzles, not two: $pinned"
    puzzle_a_fen="${servable[0]%%|*}" puzzle_a_uci="${servable[0]#*|}"
    puzzle_b_fen="${servable[1]%%|*}" puzzle_b_uci="${servable[1]#*|}"
    [[ "$puzzle_a_uci" =~ ^[a-h][1-8][a-h][1-8][qrbn]?$ && "$puzzle_b_uci" =~ ^[a-h][1-8][a-h][1-8][qrbn]?$ ]] \
        || die "a pinned puzzle is not one move: $pinned"
    log "white's puzzles: $puzzle_a_fen ($puzzle_a_uci), $puzzle_b_fen ($puzzle_b_uci)"

    # Read back: the campaign as black, the payout line as a visitor, the
    # rest as white.
    read_ok "/brands/$slug/campaigns/$campaign_id" "$token"
    holds "\"$PUZZLE_CAMPAIGN\" is not live with the past event in it" --arg p "$past_id" \
        '.status == "LIVE" and ([.events[].tournamentId] | index($p)) != null'
    read_ok "/brands/$slug/campaigns/$campaign_id/missions" "$token"
    holds "\"$PUZZLE_CAMPAIGN\"'s missions are not as seeded" \
        --argjson m1 "$m1_id" --argjson m2 "$m2_id" --argjson m3 "$m3_id" --arg p "$past_id" \
        --argjson r1 "$M1_REWARD" --argjson b1 "$M1_BUDGET" --argjson h1 "$M1_THRESHOLD" \
        --argjson r2 "$M2_REWARD" --argjson b2 "$M2_BUDGET" --argjson r3 "$M3_REWARD" --argjson b3 "$M3_BUDGET" '
        (map({key: (.id | tostring), value: .}) | from_entries) as $by
        | length == 3 and all(.[]; .status == "ACTIVE" and .minReputation == 0 and .minAccountAgeDays == 0
                                   and .rewardType == "CASH")
        and $by[$m1 | tostring].template == "PUZZLE_STREAK" and $by[$m1 | tostring].threshold == $h1
        and $by[$m1 | tostring].rewardAmount == $r1 and $by[$m1 | tostring].totalBudget == $b1
        and $by[$m2 | tostring].template == "SOLVE_PUZZLE"
        and $by[$m2 | tostring].rewardAmount == $r2 and $by[$m2 | tostring].totalBudget == $b2
        and $by[$m3 | tostring].template == "FINISH_EVENT" and $by[$m3 | tostring].tournamentId == $p
        and $by[$m3 | tostring].rewardAmount == $r3 and $by[$m3 | tostring].totalBudget == $b3
        and $by[$m3 | tostring].paid == $r3 and $by[$m3 | tostring].claimsPaid == 1
        and $by[$m1 | tostring].paid == 0 and $by[$m2 | tostring].paid == 0'
    fund_total="$(jq -r --argjson m1 "$m1_id" --argjson m2 "$m2_id" \
        '[.[] | select(.id == $m1 or .id == $m2) | .totalBudget] | add + 0' "$BODY_FILE")"
    fund_left="$(jq -r --argjson m1 "$m1_id" --argjson m2 "$m2_id" \
        '([.[] | select(.id == $m1 or .id == $m2) | .totalBudget] | add)
         - ([.[] | select(.id == $m2) | .rewardAmount] | add) + 0' "$BODY_FILE")"
    reward="$(jq -r --argjson m2 "$m2_id" '[.[] | select(.id == $m2)][0].rewardAmount + 0' "$BODY_FILE")"

    read_ok "/missions/summary?tournamentId=$past_id"
    holds "\"$PAST\"'s payout line does not show black's claim" --argjson r "$M3_REWARD" \
        '.paidTotal == $r and .players == 1 and .closed == false'
    past_paid="$(jq -r '.paidTotal + 0' "$BODY_FILE")"

    white_signs_in
    read_ok /missions "$white_token"
    holds "$E2E_WHITE_NICKNAME already holds a mission claim" 'length == 0'
    read_ok "/missions/media-consents?tournamentId=$past_id" "$white_token"
    holds "$E2E_WHITE_NICKNAME is not offered the media consents on \"$PAST\"" --argjson c "$campaign_id" \
        '[.[].purpose] == ["WINNER_BADGE", "NAME_IN_MEDIA"] and all(.[]; .place == 1 and .campaignId == $c
                                                                   and .granted == false)'
    read_ok /puzzles/hub "$white_token"
    holds "$E2E_WHITE_NICKNAME's puzzle day is not clear" \
        '(.isFreeAvailable // .freeAvailable) == true and .dayStreak == 0'
    log "\"$PUZZLE_CAMPAIGN\" reads back: live, three missions, $past_paid paid on \"$PAST\", white offered its consents"

    exports+=(
        "E2E_SPONSOR_CAMPAIGN=$PUZZLE_CAMPAIGN"
        "E2E_SPONSOR_CAMPAIGN_ID=$campaign_id"
        "E2E_SPONSOR_PUZZLE_A_FEN=$puzzle_a_fen"
        "E2E_SPONSOR_PUZZLE_A_UCI=$puzzle_a_uci"
        "E2E_SPONSOR_PUZZLE_B_FEN=$puzzle_b_fen"
        "E2E_SPONSOR_PUZZLE_B_UCI=$puzzle_b_uci"
        "E2E_SPONSOR_REWARD=$reward"
        "E2E_SPONSOR_FUND_LEFT=$fund_left"
        "E2E_SPONSOR_FUND_TOTAL=$fund_total"
        "E2E_SPONSOR_PAST_PAID=$past_paid"
    )
fi

if [[ "$role" == owner ]]; then
    # The confirmed address is what lets white take the budget over in the test.
    confirmed="$(sql white="$E2E_WHITE_NICKNAME" <<'SQL'
SELECT email_confirmed_at IS NOT NULL FROM users WHERE nickname = :'white';
SQL
)"
    [[ "$confirmed" == t ]] || die "$E2E_WHITE_NICKNAME has not confirmed their e-mail; it could not hold the budget"

    launched_id="$(ensure_campaign "$LAUNCHED" 0 "$LAUNCHED_BUDGET")"
    ensure_mission "$launched_id" SOLVE_PUZZLE "" "$LAUNCHED_REWARD" "$LAUNCHED_BUDGET" 1 > /dev/null
    current="$(campaign_status "$launched_id")"
    if [[ "$current" == DRAFT ]]; then
        top_up "$E2E_BLACK_NICKNAME" "$LAUNCHED_FUNDS"
    fi
    launch "$launched_id"
    require_money_on "$launched_id" ESCROW_HELD
    held="$(jq -r '.feeAmount + .missionBudget' "$BODY_FILE")"

    seed_quiz_drive

    # Read back: the hold as the statement lists it, and white's seat.
    read_ok "/brands/$slug/statement?campaignId=$launched_id" "$token"
    holds "the statement does not show black's hold for \"$LAUNCHED\"" \
        --arg b "$E2E_BLACK_NICKNAME" --argjson h "$held" --arg n "$LAUNCHED" \
        '[.items[] | select(.kind == "CAMPAIGN_RESERVED")] | length == 1
         and .[0].amount == -$h and .[0].payer == $b and .[0].campaignName == $n'
    reserve="$(jq -r '[.items[] | select(.kind == "CAMPAIGN_RESERVED")][0].amount | -. | tostring' "$BODY_FILE")"
    reserve="$(LC_ALL=C printf '%.2f' "$reserve")"
    white_signs_in
    read_ok /brands "$white_token"
    holds "$E2E_WHITE_NICKNAME is not an OWNER of $slug" --arg s "$slug" \
        '[.[] | select(.slug == $s)][0].myRole == "OWNER"'
    read_ok "/brands/$slug" "$white_token"
    holds "$E2E_BLACK_NICKNAME does not hold $slug's budget" --arg b "$E2E_BLACK_NICKNAME" \
        '[.members[] | select(.isBilling)] | length == 1 and .[0].nickname == $b'
    log "\"$LAUNCHED\" ($launched_id) reads back: live, $reserve held from $E2E_BLACK_NICKNAME"

    exports+=(
        "E2E_SPONSOR_LAUNCHED=$LAUNCHED"
        "E2E_SPONSOR_LAUNCH_RESERVE=$reserve"
        "E2E_SPONSOR_QUIZ_CAMPAIGN=$QUIZ_CAMPAIGN"
        "E2E_SPONSOR_QUIZ_CAMPAIGN_ID=$quiz_campaign_id"
    )
fi

if [[ "$role" == campaign ]]; then
    campaign_id="$(ensure_campaign "$SERIES_CAMPAIGN" "$SERIES_BOOST" "$SERIES_MISSIONS" series)"
    ensure_mission "$campaign_id" SOLVE_PUZZLE "" "$SERIES_REWARD" "$SERIES_MISSIONS" 1 > /dev/null

    # What white's launch will hold, on the billing member's balance; only
    # while the campaign is a draft, so a re-run after the test's launch does
    # not put the hold back.
    current="$(campaign_status "$campaign_id")"
    if [[ "$current" == DRAFT ]]; then
        top_up "$E2E_BLACK_NICKNAME" "$SERIES_FUNDS"
    fi

    youth_id="$(ensure_event "$YOUTH_EVENT" youth)"
    keep_scheduled "$youth_id" 3

    # Read back as white, who runs the test: black holding the budget, the
    # draft under its package's floor and nothing else in the way, the money
    # there for the launch, the youth event offered but kept out, the upcoming
    # one free to add.
    white_signs_in
    read_ok "/brands/$slug" "$white_token"
    holds "$E2E_WHITE_NICKNAME is not an OWNER of $slug billed to $E2E_BLACK_NICKNAME" \
        --arg w "$E2E_WHITE_NICKNAME" --arg b "$E2E_BLACK_NICKNAME" '
        ([.members[] | select(.nickname == $w)][0].role == "OWNER")
        and ([.members[] | select(.isBilling)] | length == 1 and .[0].nickname == $b)'
    read_ok "/brands/$slug/campaigns/$campaign_id" "$white_token"
    holds "\"$SERIES_CAMPAIGN\" is not a series draft held up by the package floor alone" \
        --argjson b "$SERIES_BOOST" --argjson m "$SERIES_MISSIONS" '
        .status == "DRAFT" and .packageId == "series" and .prizeBoostBudget == $b and .missionBudget == $m
        and .launchBlockers == ["BELOW_PACKAGE_MINIMUM"]'
    holds "\"$SERIES_CAMPAIGN\": gate 5 is not ESCROW_COVERED — is the stack up with E2E_MONEY_ENFORCE=true and E2E_SPONSOR_ENFORCE=true?" \
        '[.checks[] | select(.gate == 5)][0].code == "ESCROW_COVERED"'
    read_ok "/brands/$slug/events/available?campaignId=$campaign_id" "$white_token"
    holds "the events on offer to \"$SERIES_CAMPAIGN\" are not as seeded" --arg u "$upcoming_id" --arg y "$youth_id" '
        (map({key: .tournament.id, value: .}) | from_entries) as $by
        | ($by | has($u)) and $by[$u].blockedReason == null
        and ($by | has($y)) and $by[$y].blockedReason == "YOUTH_MONEY_MISSION"
        and $by[$y].tournament.youth == true and $by[$y].tournament.eventClass == "YOUTH"'
    read_ok "/tournaments/$youth_id" "$white_token"
    holds "\"$YOUTH_EVENT\" is not a scheduled youth event of $slug" --arg s "$slug" \
        '.status == "SCHEDULED" and .youth == true and .eventClass == "YOUTH"'
    read_ok /sponsors/packages
    holds "the series package is not self-serve with a floor" \
        '[.[] | select(.id == "series")][0] | .selfServe == true and .minBudget > 0 and .periodDays > 0'
    series_min="$(jq -r '[.[] | select(.id == "series")][0].minBudget + 0' "$BODY_FILE")"
    log "\"$SERIES_CAMPAIGN\" ($campaign_id) reads back: a draft under the $series_min floor, \"$YOUTH_EVENT\" kept out"

    exports+=(
        "E2E_SPONSOR_CAMPAIGN=$SERIES_CAMPAIGN"
        "E2E_SPONSOR_CAMPAIGN_ID=$campaign_id"
        "E2E_SPONSOR_YOUTH_EVENT=$YOUTH_EVENT"
        "E2E_SPONSOR_SERIES_MIN=$series_min"
    )
fi

if [[ "$role" == admin ]]; then
    granted="$(sql nick="$E2E_WHITE_NICKNAME" <<'SQL'
INSERT INTO user_roles (user_id, roles)
SELECT u.id, 'ADMIN' FROM users u
WHERE u.nickname = :'nick'
  AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.roles = 'ADMIN');
SELECT count(*) FROM user_roles r JOIN users u ON u.id = r.user_id
WHERE r.roles = 'ADMIN' AND u.nickname = :'nick';
SQL
)"
    [[ "$(printf '%s\n' "$granted" | tail -n 1)" == 1 ]] || die "$E2E_WHITE_NICKNAME did not get the ADMIN role: $granted"
    log "$E2E_WHITE_NICKNAME: admin"

    # Black's second brand, put forward for review and left there.
    pending_slug="$(ensure_brand "$PENDING_BRAND" TECH \
        "Rooftop co-working for remote chess coaches. E2E fixture." \
        "Skyline E2E Oy" "https://skyline.e2e.invalid" "Helsinki, Finland")"
    read_ok "/brands/$pending_slug" "$token"
    if [[ "$(jq -r '.status' "$BODY_FILE")" == DRAFT || "$(jq -r '.status' "$BODY_FILE")" == REJECTED ]]; then
        status="$(request POST "/brands/$pending_slug/submit" "$token")"
        [[ "$status" == 200 ]] || unexpected "POST /brands/$pending_slug/submit" "$status"
        log "$PENDING_BRAND: submitted for review"
    fi

    seed_quiz_drive

    # Read back as white, the reviewer in the test.
    white_signs_in
    read_ok /user/@me "$white_token"
    holds "$E2E_WHITE_NICKNAME is not an admin" '.roles | index("ADMIN") != null'
    read_ok /admin/sponsors/pending "$white_token"
    holds "$PENDING_BRAND is not waiting for review" --arg s "$pending_slug" --arg n "$PENDING_BRAND" \
        '[.[] | select(.slug == $s and .name == $n)] | length == 1'
    read_ok /admin/sponsors/quizzes/pending "$white_token"
    holds "\"$QUIZ_TITLE\" is not waiting for review" --argjson m "$quiz_mission_id" --arg s "$slug" --arg t "$QUIZ_TITLE" \
        '[.[] | select(.missionId == $m and .title == $t and .brandSlug == $s)] | length == 1'
    read_ok "/brands/$slug/campaigns/$quiz_campaign_id" "$white_token"
    holds "$E2E_WHITE_NICKNAME cannot read \"$QUIZ_CAMPAIGN\" held up by its quiz" \
        '(.launchBlockers | index("QUIZ_NOT_REVIEWED")) != null'
    log "$PENDING_BRAND ($pending_slug) and \"$QUIZ_TITLE\" read back as waiting for $E2E_WHITE_NICKNAME"

    exports+=(
        "E2E_SPONSOR_PENDING_BRAND=$PENDING_BRAND"
        "E2E_SPONSOR_PENDING_SLUG=$pending_slug"
        "E2E_SPONSOR_QUIZ_CAMPAIGN_ID=$quiz_campaign_id"
        "E2E_SPONSOR_QUIZ_TITLE=$QUIZ_TITLE"
    )
fi

if [[ "$role" == packages ]]; then
    white_signs_in
    read_ok /brands "$white_token"
    holds "$E2E_WHITE_NICKNAME is already on a brand" 'length == 0'
    read_ok /sponsors/packages
    holds "the series package is not sold self-serve" '[.[] | select(.id == "series")][0].selfServe == true'
    log "$E2E_WHITE_NICKNAME: on no brand; the series package is for sale"
fi

# Read back as a visitor sees it.
read_ok "/sponsors/$slug"
holds "GET /sponsors/$slug does not show the seed" \
    --arg u "$UPCOMING" --arg p "$PAST" --arg l "$LIVE" --arg w "$E2E_WHITE_NICKNAME" '
    .verified and .person.acceptsMessages
    and ([.upcoming[].name] | index($u)) != null
    and ([.live[].name] | index($l)) != null
    and ([.past[] | select(.name == $p and .winnerNickname == $w)] | length) == 1
'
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
    "E2E_SPONSOR_UPCOMING_ID=$upcoming_id" \
    "E2E_SPONSOR_PAST_ID=$past_id" \
    "E2E_SPONSOR_LIVE_ID=$live_id" \
    "E2E_SPONSOR_WINNER_AVATAR=$WINNER_AVATAR" \
    "${exports[@]}"; do
    printf 'export %s=%q\n' "${pair%%=*}" "${pair#*=}"
done
