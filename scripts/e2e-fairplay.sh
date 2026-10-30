#!/usr/bin/env bash
#
# A guilty engine-assistance verdict on one real staked round, for the front's
# fair-play E2E — on top of scripts/e2e-accounts.sh's two players. The accused
# won a $10 board; a Tribunal panel convicts them; the lock, the clawback, the
# opponent's refund and the round's annulment all come from the real verdict
# code (TribunalService.resolveOriginal), not from SQL.
#
#   accused  white is the accused: white won the round and is locked. The web
#            test files the appeal itself, and votes the fresh panel in over
#            HTTP with E2E_FAIRPLAY_PANEL.
#   victim   white is the victim: black won the round and is convicted, white is
#            refunded; then black appeals and the fresh panel overturns the
#            verdict (TribunalService.undoVerdict), so white has the refund
#            and the "verdict overturned" notification, and the archive marks
#            the case "Overturned on appeal".
#
# Through the API wherever the API can do it: the round is played by
# e2e/staked-round.js over the real broker (money enforced, so the round is
# settled and refundable), the verdict and the appeal's votes are cast by real
# moderators on POST /tribunal/cases/{id}/vote, the appeal is filed on
# POST /tribunal/cases/{id}/appeal. By SQL what no endpoint does: an
# ENGINE_ASSISTANCE case is only ever opened by the detector (off, and the
# stack runs without analysis), so the case row is written here, and the
# MODERATOR role is granted directly (becoming one through the API takes a
# 500-game, six-month-old account and a bond).
#
# The original panel is four sealed GUILTY votes under reviewer names that
# belong to nobody, plus one real moderator's open seat; that moderator's vote
# completes the panel and triggers the verdict. Fake names, because an appeal
# draws its fresh panel from moderators who were NOT on the original one — had
# the four been real, the four left would not exist and the appeal would answer
# 503 APPEAL_NO_REVIEWERS. The fake names are visible in the public archive.
#
# Five moderators (e2eMod1 votes the original case, e2eMod2..5 are the only
# ones left to seat on an appeal, so the appeal's panel is exactly those four),
# two players: seven users, under every seed script's limit of ten.
#
# Not idempotent: it plays a new round and opens a new case on every run. Run
# it once, on a fresh stack — tool/e2e_web.sh brings one up for every file.
#
# Usage (the stack must run with E2E_MONEY_ENFORCE=true — a round settled
# without enforcement is not refundable, and the verdict would pay nothing):
#   eval "$(scripts/e2e-fairplay.sh accused)"
#   eval "$(scripts/e2e-fairplay.sh victim)"
#   eval "$(scripts/e2e-fairplay.sh moderator)"
#   eval "$(scripts/e2e-fairplay.sh panelist)"
#
# Output (stdout, `export` lines only; progress goes to stderr):
#   E2E_FAIRPLAY_ROLE        accused | victim | moderator | panelist
#   E2E_FAIRPLAY_CASE_ID     the original (convicted) case
#   E2E_FAIRPLAY_GAME_ID     the round's game
#   E2E_FAIRPLAY_ACCUSED     the accused's nickname
#   E2E_FAIRPLAY_OPPONENT    the other player's nickname
#   E2E_FAIRPLAY_CLAWBACK    what the verdict took from the accused, e.g. 10.50
#   E2E_FAIRPLAY_REFUND      what it paid the opponent (stake plus fee)
#   E2E_FAIRPLAY_ACCUSED_AVAILABLE, E2E_FAIRPLAY_OPPONENT_AVAILABLE
#                            each one's available balance once the seed is done
#   E2E_FAIRPLAY_PANEL       the appeal panel's e-mails, comma-separated (their
#                            password is the players' E2E_PASSWORD)
#   E2E_FAIRPLAY_APPEAL_ID   victim: the appeal that overturned the verdict.
#                            panelist: the appeal still OPEN in front of its panel
#   E2E_FAIRPLAY_STATEMENT   panelist only: what the appellant wrote, which the
#                            server sends to a seated reviewer and nobody else
#   E2E_FAIRPLAY_MODERATOR   the e-mail of the moderator whose vote passed the
#                            sentence (e2eMod1), password as E2E_FAIRPLAY_PANEL's
#   E2E_FAIRPLAY_MODERATOR_NICKNAME  that moderator's nickname
#   E2E_FAIRPLAY_FINE        what the verdict's fine took off the accused for the
#                            panel, e.g. 2.00 (EG-667)
#   E2E_FAIRPLAY_MOD_FEE     what of it reached that moderator. The other four
#                            seats are names that belong to nobody, so the whole
#                            fine is theirs
#
# Environment:
#   E2E_WHITE, E2E_BLACK, E2E_WHITE_NICKNAME, E2E_BLACK_NICKNAME
#             from scripts/e2e-accounts.sh (required)
#   HTTP_URL  the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL      a psql that reads SQL on stdin, word-split, as in scripts/e2e-accounts.sh;
#             default `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#   E2E_PASSWORD  the moderators' password, default the players' (scripts/e2e-accounts.sh)
#   K6_NETWORK    run k6 in that Docker network instead of the host's
#
# Only for scripts/e2e-stack.sh's database: like scripts/e2e-fund.sh it refuses
# one with more than ten users.
set -euo pipefail
# The helpers run inside $(...): without this, a die in a nested substitution
# ends only that subshell and the run carries on.
shopt -s inherit_errexit

BACK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
K6_IMAGE=grafana/k6:1.8.1
HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
export HTTP_URL
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
PASSWORD="${E2E_PASSWORD:-E2e-Play-9f2c1a7b}"

read -ra PSQL_CMD <<< "$PSQL"

# No digits: a case's evidence is public, and the build fails if a figure ever
# reaches it (FairPlayRiskServiceTest) — the same line the detector writes.
EVIDENCE="Automated fair-play review flagged this account's recent staked games. The technical breakdown is available to the assigned review panel."
FAKE_REVIEWERS="e2eReviewerAda e2eReviewerBo e2eReviewerCy e2eReviewerDee"
RATIONALE_GUILTY="Engine-grade accuracy through the whole game, with no time spent on the critical moves."
RATIONALE_CLEAR="Re-checked with the statement in hand: the moves are book prep, not an engine."
STATEMENT="These were my opening preparation lines, played from memory; I can show the files and the prep dates."

log() { printf '[e2e-fairplay %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

role="${1:-}"
case "$role" in
    accused | victim | moderator | panelist) ;;
    *) die "usage: scripts/e2e-fairplay.sh accused|victim|moderator|panelist" ;;
esac

: "${E2E_WHITE:?E2E_WHITE is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK:?E2E_BLACK is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_WHITE_NICKNAME:?E2E_WHITE_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK_NICKNAME:?E2E_BLACK_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"

if [[ "$role" == accused ]]; then
    accused="$E2E_WHITE_NICKNAME"
    accused_entry="$E2E_WHITE"
    opponent="$E2E_BLACK_NICKNAME"
    loser=black
else
    accused="$E2E_BLACK_NICKNAME"
    accused_entry="$E2E_BLACK"
    opponent="$E2E_WHITE_NICKNAME"
    loser=white
fi

BODY_FILE="$(mktemp)"
RUN_LOG="$(mktemp)"
trap 'rm -f "$BODY_FILE" "$RUN_LOG"' EXIT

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

# One moderator's vote on a case.
vote() {
    local email="$1" case_id="$2" choice="$3" rationale="$4" token payload status
    token="$(sign_in "$email:$PASSWORD")"
    payload="$(jq -nc --arg c "$choice" --arg r "$rationale" '{choice: $c, rationale: $r}')"
    status="$(request POST "/tribunal/cases/$case_id/vote" "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 204 ]] || unexpected "POST /tribunal/cases/$case_id/vote ($email, $choice)" "$status"
    log "$email voted $choice on case #$case_id"
}

users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 5)) || die "this database has $users users; e2e-fairplay adds five more and seeds only a throwaway stack's"

# --- the round ---------------------------------------------------------------
"$BACK_DIR/scripts/e2e-fund.sh" "$E2E_WHITE_NICKNAME=20" "$E2E_BLACK_NICKNAME=20"

log "playing a \$10 round: $loser resigns, $accused wins it"
set +e
if command -v k6 > /dev/null && [[ -z "${K6_NETWORK:-}" ]]; then
    LOSER="$loser" k6 run --quiet "$BACK_DIR/e2e/staked-round.js" > "$RUN_LOG" 2>&1
else
    docker run --rm -i --network "${K6_NETWORK:-host}" -e HTTP_URL -e E2E_WHITE -e E2E_BLACK -e LOSER="$loser" \
        "$K6_IMAGE" run --quiet - < "$BACK_DIR/e2e/staked-round.js" > "$RUN_LOG" 2>&1
fi
k6_rc=$?
set -e
((k6_rc == 0)) || { cat "$RUN_LOG" >&2; die "e2e/staked-round.js failed (exit $k6_rc)"; }

game_id="$(grep -oE 'E2E_GAME_ID=[A-Za-z0-9_-]+' "$RUN_LOG" | head -n 1 | cut -d= -f2)"
[[ -n "$game_id" ]] || { cat "$RUN_LOG" >&2; die "k6 never printed the game id"; }

round="$(sql game="$game_id" <<'SQL'
SELECT status || ' ' || coalesce(winner_side, '-') || ' ' || coalesce(stake_amount::text, '-') || ' ' || coalesce(settled::text, '-')
FROM game_rounds WHERE game_id = :'game' AND number = 1;
SQL
)"
[[ "$round" == "RESIGN "*" 10.00 true" ]] || die "round 1 of $game_id is not a settled \$10 board: '$round' (is the stack up with E2E_MONEY_ENFORCE=true?)"
log "game $game_id: $round"

# --- the moderators ----------------------------------------------------------
# scripts/e2e-accounts.sh registers two players per call; its exports are not
# wanted here. The third call names e2eMod5 twice, which it takes as one.
mods=(e2eMod1 e2eMod2 e2eMod3 e2eMod4 e2eMod5)
# e2eMod1 -> e2e-mod1@ci.invalid
email_of() { local name="${1#e2e}"; printf 'e2e-%s@ci.invalid' "${name,,}"; }
for pair in "e2eMod1 e2eMod2" "e2eMod3 e2eMod4" "e2eMod5 e2eMod5"; do
    read -r first second <<< "$pair"
    env -u GITHUB_ENV E2E_PASSWORD="$PASSWORD" \
        E2E_WHITE_EMAIL="$(email_of "$first")" E2E_WHITE_NICKNAME="$first" \
        E2E_BLACK_EMAIL="$(email_of "$second")" E2E_BLACK_NICKNAME="$second" \
        "$BACK_DIR/scripts/e2e-accounts.sh" > /dev/null
done

granted="$(sql <<'SQL'
INSERT INTO user_roles (user_id, roles)
SELECT u.id, 'MODERATOR' FROM users u
WHERE u.nickname IN ('e2eMod1', 'e2eMod2', 'e2eMod3', 'e2eMod4', 'e2eMod5')
  AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.roles = 'MODERATOR');
SELECT count(*) FROM user_roles r JOIN users u ON u.id = r.user_id
WHERE r.roles = 'MODERATOR' AND u.nickname IN ('e2eMod1', 'e2eMod2', 'e2eMod3', 'e2eMod4', 'e2eMod5');
SQL
)"
[[ "$(printf '%s\n' "$granted" | tail -n 1)" == 5 ]] || die "not every moderator got the role: $granted"
log "${mods[*]}: moderators"

# --- the case ----------------------------------------------------------------
# Ids from Hibernate's pooled sequences, never the BIGSERIAL defaults (see
# scripts/e2e-fund.sh). closes_at three days out, as the code would set it: the
# timeout sweep decides any case past it.
case_id="$(sql game="$game_id" accused="$accused" evidence="$EVIDENCE" rationale="$RATIONALE_GUILTY" \
    reviewers="{${FAKE_REVIEWERS// /,}}" <<'SQL'
BEGIN;
INSERT INTO tribunal_cases (id, game_id, round_number, type, accused_nickname, evidence, stake, status,
                            opened_at, closes_at, timed_out, created_at, updated_at)
VALUES (nextval('tribunal_cases_seq'), :'game', 1, 'ENGINE_ASSISTANCE', :'accused', :'evidence', 10.00, 'OPEN',
        now(), now() + interval '72 hours', false, now(), now());
INSERT INTO tribunal_votes (id, case_id, reviewer_nickname, vote, rationale, sealed_at, created_at, updated_at)
SELECT nextval('tribunal_votes_seq'), currval('tribunal_cases_seq'), n, 'GUILTY', :'rationale', now(), now(), now()
FROM unnest(:'reviewers'::text[]) AS n;
INSERT INTO tribunal_votes (id, case_id, reviewer_nickname, created_at, updated_at)
VALUES (nextval('tribunal_votes_seq'), currval('tribunal_cases_seq'), 'e2eMod1', now(), now());
SELECT currval('tribunal_cases_seq');
COMMIT;
SQL
)"
case_id="$(printf '%s\n' "$case_id" | grep -E '^[0-9]+$' | tail -n 1)"
[[ -n "$case_id" ]] || die "the case was not written"
log "case #$case_id: ENGINE_ASSISTANCE against $accused, four sealed GUILTY, e2eMod1's seat open"

# The fifth vote completes the panel: resolveOriginal locks, claws back, refunds, annuls.
vote "$(email_of e2eMod1)" "$case_id" GUILTY "$RATIONALE_GUILTY"

status="$(request GET "/tribunal/archive/$case_id")"
[[ "$status" == 200 ]] || unexpected "GET /tribunal/archive/$case_id" "$status"
[[ "$(jq -r '.verdict' "$BODY_FILE")" == GUILTY ]] || unexpected "case #$case_id is not GUILTY" "$status"

money="$(sql case="$case_id" <<'SQL'
SELECT clawed_back_amount || ' ' || refunded_amount FROM fairplay_refunds WHERE case_id = :case;
SQL
)"
read -r clawback refund <<< "$money"
[[ -n "${refund:-}" ]] || die "the verdict paid no refund on case #$case_id"
locked="$(sql case="$case_id" <<'SQL'
SELECT count(*) FROM account_locks WHERE case_id = :case AND lifted_at IS NULL;
SQL
)"
[[ "$locked" == 1 ]] || die "the verdict left no lock on case #$case_id"
log "case #$case_id: GUILTY — $accused locked, $clawback clawed back, $refund refunded to $opponent"

# The fine and the panel's pay (EG-667). e2eMod1 is the only seat on this case
# that belongs to a real account -- the other four are FAKE_REVIEWERS -- so the
# whole fine is theirs, and asserting it here is what tells a seed that silently
# stopped collecting from a client test that silently stopped displaying.
fine="$(sql case="$case_id" <<'SQL'
SELECT fine_collected_amount FROM fairplay_refunds WHERE case_id = :case;
SQL
)"
mod_fee="$(sql case="$case_id" <<'SQL'
SELECT coalesce(sum(t.amount), 0) FROM balance_transactions t
  JOIN users u ON u.id = t.user_id
 WHERE u.nickname = 'e2eMod1'
   AND t.type = 'MODERATOR_FEE'
   AND t.reference_type = 'TribunalCase'
   AND t.reference_id = :'case';
SQL
)"
[[ -n "${fine:-}" ]] || die "case #$case_id recorded no fine"
log "case #$case_id: fine $fine collected, $mod_fee of it paid to e2eMod1"

# A decimal the database printed, above zero. awk rather than bash arithmetic,
# which cannot read "2.00", and rather than bc, which is not installed here.
positive() { awk -v v="$1" 'BEGIN { exit !(v + 0 > 0) }'; }

if [[ "$role" == moderator ]]; then
    positive "$fine" || die "case #$case_id collected no fine, so the panel was paid nothing"
    positive "$mod_fee" || die "case #$case_id paid e2eMod1 nothing"
fi

panel="$(email_of e2eMod2),$(email_of e2eMod3),$(email_of e2eMod4),$(email_of e2eMod5)"
appeal_id=""

# --- panelist: the appeal filed and left open in front of its panel ----------
#
# Same first move as `victim`, and deliberately no votes after it: the point is
# a reviewer opening a re-hearing nobody has decided, reading the statement the
# server sends only to a seated panel (EG-670/EG-572).
if [[ "$role" == panelist ]]; then
    token="$(sign_in "$accused_entry")"
    payload="$(jq -nc --arg s "$STATEMENT" '{statement: $s}')"
    status="$(request POST "/tribunal/cases/$case_id/appeal" "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /tribunal/cases/$case_id/appeal" "$status"
    appeal_id="$(jq -r '.appealCaseId // empty' "$BODY_FILE")"
    [[ -n "$appeal_id" ]] || unexpected "the appeal of case #$case_id has no id" "$status"

    open_votes="$(sql appeal="$appeal_id" <<'SQL'
SELECT count(*) FROM tribunal_votes WHERE case_id = :appeal AND sealed_at IS NULL;
SQL
)"
    [[ "$open_votes" == 4 ]] || die "appeal #$appeal_id seated $open_votes open seats, not 4"
    log "appeal #$appeal_id: open, four seats unsealed (e2eMod2..5)"
fi

# --- victim: the appeal that overturns it -------------------------------------
if [[ "$role" == victim ]]; then
    token="$(sign_in "$accused_entry")"
    payload="$(jq -nc --arg s "$STATEMENT" '{statement: $s}')"
    status="$(request POST "/tribunal/cases/$case_id/appeal" "$token" "$payload")"
    [[ "$status" == 200 || "$status" == 201 ]] || unexpected "POST /tribunal/cases/$case_id/appeal" "$status"
    appeal_id="$(jq -r '.appealCaseId // empty' "$BODY_FILE")"
    [[ -n "$appeal_id" ]] || unexpected "the appeal of case #$case_id has no id" "$status"
    log "$accused appealed: case #$appeal_id"

    seated="$(sql appeal="$appeal_id" <<'SQL'
SELECT reviewer_nickname FROM tribunal_votes WHERE case_id = :appeal ORDER BY reviewer_nickname;
SQL
)"
    [[ "$(printf '%s' "$seated" | tr '\n' ' ')" == "e2eMod2 e2eMod3 e2eMod4 e2eMod5" ]] \
        || die "appeal #$appeal_id seated '$seated', not e2eMod2..5"
    for mod in e2eMod2 e2eMod3 e2eMod4 e2eMod5; do
        vote "$(email_of "$mod")" "$appeal_id" NOT_GUILTY "$RATIONALE_CLEAR"
    done

    status="$(request GET "/tribunal/archive/$case_id")"
    [[ "$status" == 200 ]] || unexpected "GET /tribunal/archive/$case_id" "$status"
    [[ "$(jq -r '.overturnedAt // empty' "$BODY_FILE")" != "" ]] \
        || unexpected "case #$case_id was not overturned by appeal #$appeal_id" "$status"
    log "appeal #$appeal_id: overturned — $accused unlocked, $opponent keeps the refund"
fi

# Where the money ended up, as each player's balance shows it.
balance_of() {
    printf '%s\n' "SELECT b.available_amount FROM user_balances b JOIN users u ON u.id = b.user_id
        WHERE u.nickname = :'nick' AND b.currency = 'USD';" | sql nick="$1"
}
accused_available="$(balance_of "$accused")"
opponent_available="$(balance_of "$opponent")"
log "balances: $accused $accused_available, $opponent $opponent_available"

for pair in \
    "E2E_FAIRPLAY_ROLE=$role" \
    "E2E_FAIRPLAY_CASE_ID=$case_id" \
    "E2E_FAIRPLAY_GAME_ID=$game_id" \
    "E2E_FAIRPLAY_ACCUSED=$accused" \
    "E2E_FAIRPLAY_OPPONENT=$opponent" \
    "E2E_FAIRPLAY_CLAWBACK=$clawback" \
    "E2E_FAIRPLAY_REFUND=$refund" \
    "E2E_FAIRPLAY_ACCUSED_AVAILABLE=$accused_available" \
    "E2E_FAIRPLAY_OPPONENT_AVAILABLE=$opponent_available" \
    "E2E_FAIRPLAY_PANEL=$panel" \
    "E2E_FAIRPLAY_APPEAL_ID=$appeal_id" \
    "E2E_FAIRPLAY_MODERATOR=$(email_of e2eMod1)" \
    "E2E_FAIRPLAY_MODERATOR_NICKNAME=e2eMod1" \
    "E2E_FAIRPLAY_FINE=$fine" \
    "E2E_FAIRPLAY_MOD_FEE=$mod_fee" \
    "E2E_FAIRPLAY_STATEMENT=$STATEMENT"; do
    printf 'export %s=%q\n' "${pair%%=*}" "${pair#*=}"
done
