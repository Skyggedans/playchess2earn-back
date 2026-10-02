#!/usr/bin/env bash
#
# Puts money on throwaway E2E players' balances, for a scenario that stakes it
# (e2e/staked-rematch.js through scripts/e2e-staked-series.sh). The stack has no
# deposit chain and no dev profile, so this writes what /dev/wallet/credit
# would: the balance row, and one ADJUSTMENT row in the ledger, referenced
# 'E2eSeed'. Ids come from Hibernate's pooled sequences (<table>_seq), not the
# BIGSERIAL defaults V33 left on the columns, so the application's own inserts
# never collide with them.
#
# Usage:
#   scripts/e2e-fund.sh <nickname>=<amount> [<nickname>=<amount> ...]
#   scripts/e2e-fund.sh e2eWhite=20 e2eBlack=100
#
# Environment:
#   PSQL  a psql that reads SQL on stdin, word-split, as in scripts/e2e-accounts.sh;
#         default `docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA`
#
# Only for scripts/e2e-stack.sh's database: it refuses one with more than ten
# users, which no throwaway stack has. E2E_FUND_MAX_USERS raises that line for a
# throwaway stack that needs more players (scripts/e2e-cluster.sh players).

set -euo pipefail

PSQL="${PSQL:-docker exec -i pc2e-e2e-pg psql -U postgres -d chess -tA}"
read -ra PSQL_CMD <<< "$PSQL"

die() { printf 'e2e-fund: %s\n' "$*" >&2; exit 1; }

(($#)) || die "usage: scripts/e2e-fund.sh <nickname>=<amount> ..."

users="$(printf 'SELECT count(*) FROM users;\n' | "${PSQL_CMD[@]}" -v ON_ERROR_STOP=1)" \
    || die "psql failed (PSQL=$PSQL)"

max_users="${E2E_FUND_MAX_USERS:-10}"
[[ "$max_users" =~ ^[0-9]+$ ]] || die "E2E_FUND_MAX_USERS is not a number: $max_users"

((users <= max_users)) || die "this database has $users users; e2e-fund writes money only on a throwaway stack's"

for pair in "$@"; do
    nickname="${pair%%=*}"
    amount="${pair#*=}"

    [[ "$nickname" =~ ^[A-Za-z0-9_.-]+$ ]] || die "not a nickname: $nickname"
    [[ "$amount" =~ ^[0-9]+(\.[0-9]{1,2})?$ ]] || die "not an amount: $amount"

    balance="$(
        "${PSQL_CMD[@]}" -v ON_ERROR_STOP=1 -v nick="$nickname" -v amount="$amount" <<'SQL'
BEGIN;
INSERT INTO user_balances (id, user_id, currency, available_amount, pending_amount, version, created_at, updated_at)
SELECT nextval('user_balances_seq'), id, 'USD', 0, 0, 0, now(), now() FROM users WHERE nickname = :'nick'
ON CONFLICT (user_id, currency) DO NOTHING;
UPDATE user_balances b
SET available_amount = b.available_amount + :amount, version = b.version + 1, updated_at = now()
FROM users u
WHERE u.id = b.user_id AND u.nickname = :'nick' AND b.currency = 'USD';
INSERT INTO balance_transactions (id, user_id, currency, type, amount, balance_after, reference_type, created_at, updated_at)
SELECT nextval('balance_transactions_seq'), b.user_id, 'USD', 'ADJUSTMENT', :amount, b.available_amount, 'E2eSeed', now(), now()
FROM user_balances b JOIN users u ON u.id = b.user_id
WHERE u.nickname = :'nick' AND b.currency = 'USD';
SELECT b.available_amount FROM user_balances b JOIN users u ON u.id = b.user_id
WHERE u.nickname = :'nick' AND b.currency = 'USD';
COMMIT;
SQL
    )" || die "funding $nickname failed"

    balance="$(printf '%s\n' "$balance" | grep -E '^[0-9]+(\.[0-9]+)?$' | tail -n 1)"

    [[ -n "$balance" ]] || die "no player $nickname on this stack"

    printf 'e2e-fund: %s now has %s available\n' "$nickname" "$balance" >&2
done
