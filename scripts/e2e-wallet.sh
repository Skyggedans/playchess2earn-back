#!/usr/bin/env bash
#
# A wallet seed for the front's withdrawal and KYC E2E — on top of
# scripts/e2e-accounts.sh's two players, on a stand that runs its own chain
# (E2E_CHAIN=anvil scripts/e2e-stack.sh up): white is funded with $300 and black
# is an admin, so the test can approve or reject what white asks for. Nothing is
# played; the money and the role are written by SQL, the way a throwaway stack's
# other seeds do (scripts/e2e-fund.sh), and everything else goes through the API.
#
#   withdraw  white has $300 available and no KYC at all.
#   kyc       white has also been through a verification that failed: the ID
#             photo and the selfie were uploaded and submitted, and black, the
#             admin, rejected it with a reason on the ID alone — so the selfie
#             stays ACCEPTED and the ID is REJECTED, the state a retake starts
#             from. The script reads GET /kyc back as white and checks that.
#
# Usage (the stack must run with E2E_CHAIN=anvil):
#   eval "$(scripts/e2e-wallet.sh withdraw)"
#   eval "$(scripts/e2e-wallet.sh kyc)"
#
# Output (stdout, `export` lines only; progress goes to stderr):
#   E2E_WALLET_ROLE          withdraw | kyc
#   E2E_WALLET_ADMIN_EMAIL   black's e-mail (the password is E2E_PASSWORD)
#   E2E_WALLET_AVAILABLE     white's available balance, e.g. 300.00
#   E2E_WALLET_ALLOWANCE     what white may withdraw without KYC, as the stand's quote says, e.g. 100.00
#   E2E_WALLET_DESTINATION   Anvil account #9, a withdrawal's address
#   E2E_WALLET_RPC_URL       the stand's chain
#   E2E_WALLET_USDT, E2E_WALLET_USDC   the mock tokens' contracts
#   E2E_WALLET_KYC_REASON    kyc only: the reason black gave for the ID photo
#
# Environment:
#   E2E_WHITE, E2E_BLACK, E2E_WHITE_NICKNAME, E2E_BLACK_NICKNAME
#             from scripts/e2e-accounts.sh (required)
#   HTTP_URL  the backend, default http://localhost:18080 (scripts/e2e-stack.sh)
#   PSQL      a psql that reads SQL on stdin, word-split, as in scripts/e2e-accounts.sh;
#             default `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#   E2E_ANVIL_PORT  the chain's port on the host, default 18545
#
# Not idempotent: it funds white again and files a new verification on every
# run. Only for scripts/e2e-stack.sh's database: it refuses one with more than
# the two players.
set -euo pipefail
# The helpers run inside $(...): without this, a die in a nested substitution
# ends only that subshell and the run carries on.
shopt -s inherit_errexit

BACK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
HTTP_URL="${HTTP_URL:-http://localhost:18080}"
HTTP_URL="${HTTP_URL%/}"
PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
ANVIL_PORT="${E2E_ANVIL_PORT:-18545}"
PHOTO="$BACK_DIR/scripts/e2e-fixtures/kyc-photo.jpg"
FUNDING=300
# Anvil's account #9, and the mock tokens scripts/e2e-stack.sh deploys.
DESTINATION=0xa0Ee7A142d267C1f36714E4a8F75612F20a79720
USDT_CONTRACT=0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512
USDC_CONTRACT=0x5FbDB2315678afecb367f032d93F642f64180aa3
KYC_REASON="The photo is blurred and the bottom corners are cropped — the document number isn't readable."

read -ra PSQL_CMD <<< "$PSQL"

log() { printf '[e2e-wallet %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

role="${1:-}"
[[ "$role" == withdraw || "$role" == kyc ]] || die "usage: scripts/e2e-wallet.sh withdraw|kyc"

: "${E2E_WHITE:?E2E_WHITE is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK:?E2E_BLACK is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_WHITE_NICKNAME:?E2E_WHITE_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"
: "${E2E_BLACK_NICKNAME:?E2E_BLACK_NICKNAME is not set; eval \"\$(scripts/e2e-accounts.sh)\" first}"

[[ -f "$PHOTO" ]] || die "the fixture $PHOTO is missing"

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

# Uploads the fixture as one KYC document under the owner's own file name.
upload() {
    local token="$1" kind="$2" name="$3" status
    status="$(curl -sS -m 30 -o "$BODY_FILE" -w '%{http_code}' -X POST \
        -H "Authorization: Bearer $token" -F "file=@$PHOTO;filename=$name;type=image/jpeg" \
        "$HTTP_URL/kyc/documents?kind=$kind" || true)"
    [[ "$status" == 200 ]] || unexpected "POST /kyc/documents?kind=$kind" "$status"
    log "white uploaded $kind as $name"
}

# --- the stand ---------------------------------------------------------------
users="$(printf 'SELECT count(*) FROM users;\n' | sql)"
((users <= 2)) || die "this database has $users users; e2e-wallet seeds only a throwaway stack's two players"

white_token="$(sign_in "$E2E_WHITE")"
black_token="$(sign_in "$E2E_BLACK")"

status="$(request GET /wallet/networks "$white_token")"
[[ "$status" == 200 ]] || unexpected "GET /wallet/networks" "$status"
[[ "$(jq -r '[.[].network] | index("ETH") != null' "$BODY_FILE")" == true ]] \
    || die "the stack has no Ethereum network: bring it up with E2E_CHAIN=anvil scripts/e2e-stack.sh up"

# --- the money and the role --------------------------------------------------
"$BACK_DIR/scripts/e2e-fund.sh" "$E2E_WHITE_NICKNAME=$FUNDING"

granted="$(sql nick="$E2E_BLACK_NICKNAME" <<'SQL'
INSERT INTO user_roles (user_id, roles)
SELECT u.id, 'ADMIN' FROM users u
WHERE u.nickname = :'nick'
  AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.roles = 'ADMIN');
SELECT count(*) FROM user_roles r JOIN users u ON u.id = r.user_id
WHERE r.roles = 'ADMIN' AND u.nickname = :'nick';
SQL
)"
[[ "$(printf '%s\n' "$granted" | tail -n 1)" == 1 ]] || die "$E2E_BLACK_NICKNAME did not get the ADMIN role: $granted"
log "$E2E_BLACK_NICKNAME: admin"

# --- the failed verification -------------------------------------------------
if [[ "$role" == kyc ]]; then
    upload "$white_token" ID_DOCUMENT passport-front.jpg
    upload "$white_token" SELFIE selfie.jpg

    status="$(request POST /kyc/submit "$white_token")"
    [[ "$status" == 200 ]] || unexpected "POST /kyc/submit" "$status"

    status="$(request GET "/admin/kyc?status=PENDING" "$black_token")"
    [[ "$status" == 200 ]] || unexpected "GET /admin/kyc?status=PENDING" "$status"
    verification="$(jq -r --arg n "$E2E_WHITE_NICKNAME" '[.[] | select(.nickname == $n)][0].id // empty' "$BODY_FILE")"
    [[ -n "$verification" ]] || unexpected "no PENDING verification for $E2E_WHITE_NICKNAME" "$status"

    payload="$(jq -nc --arg r "$KYC_REASON" '{idDocumentReason: $r}')"
    status="$(request POST "/admin/kyc/$verification/reject" "$black_token" "$payload")"
    [[ "$status" == 200 ]] || unexpected "POST /admin/kyc/$verification/reject" "$status"
    log "verification #$verification: ID rejected, selfie left alone"

    status="$(request GET /kyc "$white_token")"
    [[ "$status" == 200 ]] || unexpected "GET /kyc" "$status"
    standing="$(jq -r '[.status, (.documents[] | select(.kind == "ID_DOCUMENT") | .status),
        (.documents[] | select(.kind == "SELFIE") | .status)] | join(" ")' "$BODY_FILE")"
    [[ "$standing" == "REJECTED REJECTED ACCEPTED" ]] \
        || unexpected "GET /kyc reads '$standing', not 'REJECTED REJECTED ACCEPTED'" "$status"
    [[ "$(jq -r '.documents[] | select(.kind == "ID_DOCUMENT") | .rejectionReason' "$BODY_FILE")" == "$KYC_REASON" ]] \
        || unexpected "GET /kyc does not carry the ID reason" "$status"
    log "white's standing: $standing"
fi

# --- what the test reads -----------------------------------------------------
available="$(sql nick="$E2E_WHITE_NICKNAME" <<'SQL'
SELECT to_char(b.available_amount, 'FM999999990.00') FROM user_balances b
JOIN users u ON u.id = b.user_id WHERE u.nickname = :'nick' AND b.currency = 'USD';
SQL
)"
available="$(printf '%s\n' "$available" | tail -n 1)"
[[ "$available" =~ ^[0-9]+\.[0-9]{2}$ ]] || die "white's balance does not read as an amount: '$available'"

status="$(request GET "/wallet/withdrawal-quote?network=ETH" "$white_token")"
[[ "$status" == 200 ]] || unexpected "GET /wallet/withdrawal-quote?network=ETH" "$status"
allowance="$(jq -r '.unverifiedAllowanceUsd // empty' "$BODY_FILE")"
[[ -n "$allowance" ]] || die "the quote has no allowance: the stack runs without KYC_ALLOWANCE_ENFORCE (E2E_CHAIN=anvil sets it)"
allowance="$(printf '%.2f' "$allowance")"

status="$(request GET /admin/withdrawals "$black_token")"
[[ "$status" == 200 ]] || unexpected "GET /admin/withdrawals as $E2E_BLACK_NICKNAME" "$status"
log "white has $available available (allowance $allowance); the admin answers /admin/withdrawals"

printf 'export %s=%q\n' \
    E2E_WALLET_ROLE "$role" \
    E2E_WALLET_ADMIN_EMAIL "${E2E_BLACK%%:*}" \
    E2E_WALLET_AVAILABLE "$available" \
    E2E_WALLET_ALLOWANCE "$allowance" \
    E2E_WALLET_DESTINATION "$DESTINATION" \
    E2E_WALLET_RPC_URL "http://127.0.0.1:$ANVIL_PORT" \
    E2E_WALLET_USDT "$USDT_CONTRACT" \
    E2E_WALLET_USDC "$USDC_CONTRACT"
[[ "$role" == kyc ]] && printf 'export %s=%q\n' E2E_WALLET_KYC_REASON "$KYC_REASON"
true
