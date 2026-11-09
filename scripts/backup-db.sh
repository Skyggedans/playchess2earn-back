#!/usr/bin/env bash
#
# Nightly logical backup of the production database (EG-699).
#
# Until this, the only dump was the one deploy.sh takes when a deploy brings a
# migration, on the same disk as the database. This one runs every night from
# deploy/gcp-stand/pc2e-backup.timer:
#
#   1. pg_dump -Fc from the running Postgres container into $BACKUP_DIR/daily,
#      written under a temporary name and renamed only once pg_restore can
#      read it back -- a half-written dump never looks like a backup;
#   2. on Sundays, a hard link of it into $BACKUP_DIR/weekly;
#   3. keeps the newest $KEEP_DAILY daily and $KEEP_WEEKLY weekly dumps;
#   4. copies it off the VM when $BACKUP_BUCKET is set (gs://..., another
#      region), since a dump on the database's own disk dies with that disk;
#   5. stamps $BACKUP_DIR/last-success, which the age check reads.
#
# Usage:  scripts/backup-db.sh            # take a backup
#         scripts/backup-db.sh --check    # fail if the newest is older than $MAX_AGE_HOURS
#
# Environment: BACKUP_DIR (/var/backups/pc2e), PG_CONTAINER
# (playchess2earn-back-postgres-1), PG_DATABASE (chess), KEEP_DAILY (7),
# KEEP_WEEKLY (4), BACKUP_BUCKET (unset = local only), MAX_AGE_HOURS (26).
set -euo pipefail

BACKUP_DIR="${BACKUP_DIR:-/var/backups/pc2e}"
PG_CONTAINER="${PG_CONTAINER:-playchess2earn-back-postgres-1}"
PG_DATABASE="${PG_DATABASE:-chess}"
KEEP_DAILY="${KEEP_DAILY:-7}"
KEEP_WEEKLY="${KEEP_WEEKLY:-4}"
MAX_AGE_HOURS="${MAX_AGE_HOURS:-26}"

log() { printf '%s %s\n' "$(date -u +%FT%TZ)" "$*"; }
die() { log "FAILED: $*" >&2; exit 1; }

if [[ "${1:-}" == --check ]]; then
    stamp="$BACKUP_DIR/last-success"
    [[ -f "$stamp" ]] || die "no backup has ever succeeded ($stamp is missing)"
    age_hours=$(( ($(date +%s) - $(stat -c %Y "$stamp" 2>/dev/null || stat -f %m "$stamp")) / 3600 ))
    (( age_hours < MAX_AGE_HOURS )) || die "the newest backup is ${age_hours}h old (limit ${MAX_AGE_HOURS}h)"
    log "newest backup is ${age_hours}h old"
    exit 0
fi

mkdir -p "$BACKUP_DIR/daily" "$BACKUP_DIR/weekly"

name="$PG_DATABASE-$(date -u +%Y-%m-%dT%H%MZ).dump"
partial="$BACKUP_DIR/daily/.$name.partial"
final="$BACKUP_DIR/daily/$name"

trap 'rm -f "$partial"' EXIT

log "dumping $PG_DATABASE from $PG_CONTAINER"
docker exec "$PG_CONTAINER" sh -c "pg_dump -U \"\$POSTGRES_USER\" -Fc \"$PG_DATABASE\"" > "$partial"

[[ -s "$partial" ]] || die "pg_dump produced an empty file"
docker exec -i "$PG_CONTAINER" pg_restore --list < "$partial" > /dev/null || die "pg_restore cannot read the dump back"

mv "$partial" "$final"
log "wrote $final ($(du -h "$final" | cut -f1))"

if [[ "$(date -u +%u)" == 7 ]]; then
    ln -f "$final" "$BACKUP_DIR/weekly/$name"
    log "kept as this week's backup"
fi

prune() {
    local dir="$1" keep="$2"

    # Names sort by time; everything but the newest $keep goes.
    find "$dir" -maxdepth 1 -name "$PG_DATABASE-*.dump" | sort -r | tail -n +"$((keep + 1))" | while read -r old; do
        rm -f "$old"
        log "pruned $old"
    done
}

prune "$BACKUP_DIR/daily" "$KEEP_DAILY"
prune "$BACKUP_DIR/weekly" "$KEEP_WEEKLY"

if [[ -n "${BACKUP_BUCKET:-}" ]]; then
    gcloud storage cp --quiet "$final" "$BACKUP_BUCKET/daily/$name"
    log "copied to $BACKUP_BUCKET/daily/$name"
fi

touch "$BACKUP_DIR/last-success"
log "done"
