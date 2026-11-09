#!/usr/bin/env bash
#
# Restores a dump taken by scripts/backup-db.sh (EG-699).
#
# Into a database that must not exist yet, so a restore can never overwrite
# live data by mistake: restore next to the live one, check it, and only then
# swap (docs/gcp-stand.md, "Backups and restore").
#
# Usage:  scripts/restore-db.sh <dump> <new-database-name>
#
# Environment: PG_CONTAINER (playchess2earn-back-postgres-1).
set -euo pipefail

dump="${1:?usage: scripts/restore-db.sh <dump> <new-database-name>}"
target="${2:?usage: scripts/restore-db.sh <dump> <new-database-name>}"
PG_CONTAINER="${PG_CONTAINER:-playchess2earn-back-postgres-1}"

[[ -s "$dump" ]] || { echo "no such dump, or it is empty: $dump" >&2; exit 1; }

psql() { docker exec -i "$PG_CONTAINER" sh -c "psql -U \"\$POSTGRES_USER\" -v ON_ERROR_STOP=1 -qAt $*"; }

if [[ "$(psql "-d postgres -c \"select 1 from pg_database where datname = '$target'\"")" == 1 ]]; then
    echo "database $target already exists; restore into a new name" >&2
    exit 1
fi

psql "-d postgres -c 'create database \"$target\"'"
docker exec -i "$PG_CONTAINER" sh -c "pg_restore -U \"\$POSTGRES_USER\" --no-owner --exit-on-error -d \"$target\"" < "$dump"

echo "restored $dump into $target:"
psql "-d \"$target\" -c \"select 'users', count(*) from users union all select 'games', count(*) from games union all select 'balance_transactions', count(*) from balance_transactions\""
