#!/usr/bin/env bash
#
# Restore the production backup onto a Compute Engine stand created by
# scripts/gcp-stand.sh.
#
# What it moves across, from ~/Downloads (the 2026-10-18 host backup):
#   playchess2earn-back-<date>.tar.zst   the backend checkout INCLUDING data/ —
#                                        the physical Postgres 18 cluster, .env
#                                        and credentials.json
#   playchess2earn-front-<date>.tar.zst  the web checkout
#   nginx-<date>.tar.zst                 /etc/nginx as it stood on the old host
#
# The cluster is a physical copy, so it is restored by putting the directory
# back and giving it to uid 999 (the postgres user inside postgres:18) — no
# dump/restore, no migration run. A logical dump is the fallback:
# ~/Downloads/pc2e-dumps/chess-2026-10-17-1309-pre-504cc5ff.dump.
#
# TLS certificates were NOT in the backup; certbot reissues them, which is why
# the DNS records have to point at the stand before --certs runs.
#
# Usage, from anywhere:
#   scripts/gcp-restore.sh --upload            # push the archives to the VM
#   scripts/gcp-restore.sh --extract           # unpack them, fix ownership, patch .env
#   scripts/gcp-restore.sh --certs             # issue the certificates (needs live DNS)
#   scripts/gcp-restore.sh --nginx             # put /etc/nginx back and reload
#   scripts/gcp-restore.sh --up                # first boot: build and start the stack
#   scripts/gcp-restore.sh --all               # every step above, in order
#   scripts/gcp-restore.sh <steps> --dry-run   # print what would run
#
# Options:
#   --domain <base>   rewrite the restored .env and nginx from playchess2earn.com
#                     to this base (e.g. stand.playchess2earn.com), so the stand
#                     can run beside production instead of taking its names.
#                     Omitted = keep production's own names: that is a cutover.
#   --backup-date <d> which archive set to use (default 2026-10-18)
#
# Environment: as scripts/gcp-stand.sh — GCP_PROJECT, GCP_ZONE, STAND_NAME.
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$CHECKOUT"

NAME="${STAND_NAME:-pc2e-stand}"
REGION="${GCP_REGION:-europe-west4}"
ZONE="${GCP_ZONE:-${REGION}-a}"
BACKUP_DATE="2026-10-18"
DOWNLOADS="${HOME}/Downloads"
DOMAIN=""
DRY_RUN=false
DO_UPLOAD=false DO_EXTRACT=false DO_NGINX=false DO_CERTS=false DO_UP=false
ANY=false

usage() { sed -n '2,40p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        --upload)  DO_UPLOAD=true; ANY=true ;;
        --extract) DO_EXTRACT=true; ANY=true ;;
        --nginx)   DO_NGINX=true; ANY=true ;;
        --certs)   DO_CERTS=true; ANY=true ;;
        --up)      DO_UP=true; ANY=true ;;
        --all)     DO_UPLOAD=true; DO_EXTRACT=true; DO_NGINX=true; DO_CERTS=true; DO_UP=true; ANY=true ;;
        --domain)  shift; DOMAIN="${1:?--domain needs a value}" ;;
        --backup-date) shift; BACKUP_DATE="${1:?--backup-date needs a value}" ;;
        --dry-run) DRY_RUN=true ;;
        -h|--help) usage ;;
        *) echo "unknown argument: $1" >&2; usage 2 ;;
    esac
    shift
done
$ANY || usage 2

log()  { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31mABORT:\033[0m %s\n' "$*" >&2; exit 1; }
run()  { printf '   $ %s\n' "$*"; if ! $DRY_RUN; then "$@"; fi; }

command -v gcloud >/dev/null || die "gcloud is not installed"
PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null)}"
[[ -n "$PROJECT" && "$PROJECT" != "(unset)" ]] || die "no project — gcloud config set project <id>"
G=(gcloud --project="$PROJECT" --quiet)

BACK_TAR="$DOWNLOADS/playchess2earn-back-${BACKUP_DATE}.tar.zst"
FRONT_TAR="$DOWNLOADS/playchess2earn-front-${BACKUP_DATE}.tar.zst"
NGINX_TAR="$DOWNLOADS/nginx-${BACKUP_DATE}.tar.zst"

# Run a command on the stand. Quoted as one string so the remote shell sees it
# whole; `set -e` there too, so a failed step does not look like a success.
vm() {
    local script="$1" label
    # The scripts below are heredoc-style and open with a newline, so take the
    # first line that actually has something on it as the trace label.
    label="$(printf '%s\n' "$script" | sed -e 's/^[[:space:]]*//' -e '/^$/d' | head -1)"
    printf '   [vm] %s\n' "${label:0:88}"
    if ! $DRY_RUN; then
        "${G[@]}" compute ssh "$NAME" --zone="$ZONE" --command="set -euo pipefail; $script"
    fi
}

if $DO_UPLOAD; then
    log "Checking the archives"
    for f in "$BACK_TAR" "$FRONT_TAR" "$NGINX_TAR"; do
        [[ -f "$f" ]] || die "missing $f"
        printf '   %s  %s\n' "$(du -h "$f" | cut -f1)" "$(basename "$f")"
    done

    log "Uploading to the stand (~600 MB)"
    run "${G[@]}" compute scp "$BACK_TAR" "$FRONT_TAR" "$NGINX_TAR" "$NAME:~/" --zone="$ZONE"
fi

if $DO_EXTRACT; then
    log "Unpacking the checkouts"
    # Each archive carries its own top-level directory: playchess2earn-back
    # (data/ — the cluster — plus .env and credentials.json) and
    # playchess2earn-front, which is the name the restored .env already points
    # WEB_CHECKOUT at. zstd comes from the startup script, so no apt here.
    #
    # A checkout that is already present is left alone rather than re-extracted:
    # once data/ belongs to uid 999 with mode 0700, an unprivileged tar cannot
    # write into it, so a blind re-run dies half way through. Remove the
    # directory with sudo to force a clean one.
    vm "
        cd \$HOME
        for a in playchess2earn-back playchess2earn-front; do
            if [ -d \$a ]; then
                echo \"\$a: already extracted, left alone\"
            else
                zstd -dc \${a}-${BACKUP_DATE}.tar.zst | tar -x
                echo \"\$a: extracted\"
            fi
        done
        # The archive records the cluster as uid 999 — the postgres user inside
        # postgres:18 — and only root can hand it back. Every check below it
        # needs sudo too: PGDATA is mode 0700 and no longer ours to read.
        sudo chown -R 999:999 playchess2earn-back/data
        sudo test -f playchess2earn-back/data/18/docker/PG_VERSION
        echo \"cluster: PG \$(sudo cat playchess2earn-back/data/18/docker/PG_VERSION), \$(sudo du -sh playchess2earn-back/data | cut -f1)\"
        grep -E '^WEB_CHECKOUT=' playchess2earn-back/.env || echo 'WEB_CHECKOUT unset — deploy.sh would look for ../playchess2earn'
    "

    log "Patching .env for this host"
    IP="$("${G[@]}" compute addresses describe "${NAME}-ip" --region="$REGION" --format='value(address)' 2>/dev/null || true)"
    [[ -n "$IP" ]] || die "could not read the stand's address — is ${NAME}-ip reserved?"
    echo "   LIVEKIT_NODE_IP -> $IP"
    # LIVEKIT_NODE_IP is the address clients are told to send media to. The
    # backup carries the old host's, which would black-hole every call.
    vm "
        cd \$HOME/playchess2earn-back
        cp .env .env.bak.restore-\$(date +%Y%m%d%H%M%S)
        if grep -q '^LIVEKIT_NODE_IP=' .env; then
            sed -i 's|^LIVEKIT_NODE_IP=.*|LIVEKIT_NODE_IP=${IP}|' .env
        else
            echo 'LIVEKIT_NODE_IP=${IP}' >> .env
        fi
        grep '^LIVEKIT_NODE_IP=' .env
    "

    if [[ -n "$DOMAIN" ]]; then
        log "Renaming playchess2earn.com -> $DOMAIN in .env"
        # Every URL key at once: API_DOMAIN, URLS_*, CORS_SUBDOMAINS,
        # JWT_REDIRECT_URIS_WEB_ENDPOINT, LIVEKIT_URL and the two webhook URLs.
        vm "
            cd \$HOME/playchess2earn-back
            sed -i 's|playchess2earn\\.com|${DOMAIN}|g' .env
            grep -E '^(API_DOMAIN|URLS_|CORS_SUBDOMAINS|JWT_REDIRECT_URIS_WEB_ENDPOINT|LIVEKIT_URL|LIVEKIT_WEBHOOK_URL|LIVEKIT_EGRESS_WS_URL)' .env
        "
        warn "the Google OAuth client needs ${DOMAIN} added to its authorised redirect URIs, or sign-in will fail"
    fi
fi

# Certificates come BEFORE the site configs, not after: the restored configs
# reference /etc/letsencrypt/live/<domain>/, so with the certificates missing
# `nginx -t` fails, nginx will not start, and certbot's --nginx plugin has
# nothing to drive. `certonly --standalone` sidesteps that by binding :80
# itself, which is why nginx is stopped around it.
if $DO_CERTS; then
    base="${DOMAIN:-playchess2earn.com}"
    IP="$("${G[@]}" compute addresses describe "${NAME}-ip" --region="$REGION" --format='value(address)' 2>/dev/null || true)"
    [[ -n "$IP" ]] || die "could not read the stand's address"
    log "Issuing certificates for $base, api.$base, livekit.$base"
    # A name is only attempted when it already resolves to this host. Asking
    # Let's Encrypt to validate one that cannot answer burns the failed-validation
    # rate limit (5 per hostname per hour) for nothing — and a Cloudflare-proxied
    # record resolves to Cloudflare, so the orange cloud is caught here too.
    vm "
        set +e
        skipped=''
        for d in ${base} api.${base} livekit.${base}; do
            # EVERY A record has to be this host, not just the first. A name
            # left pointing at two addresses is served round-robin, and the
            # http-01 challenge can be sent to the other one — which fails and
            # spends the rate limit.
            got=\$(getent ahostsv4 \$d | awk '{print \$1}' | sort -u | tr '\\n' ' ' | sed 's/ \$//')
            if [ \"\$got\" != \"${IP}\" ]; then
                echo \"\$d: SKIPPED — resolves to [\${got:-nothing}], wanted exactly [${IP}]\"
                skipped=\"\$skipped \$d\"
                continue
            fi
            if sudo test -f /etc/letsencrypt/live/\$d/fullchain.pem; then
                echo \"\$d: certificate already present\"
                continue
            fi
            sudo systemctl stop nginx
            sudo certbot certonly --standalone --non-interactive --agree-tos \
                -m ops@playchess2earn.com -d \$d
            if [ \$? -eq 0 ]; then echo \"\$d: issued\"; else echo \"\$d: FAILED\"; skipped=\"\$skipped \$d\"; fi
        done
        sudo systemctl start nginx
        echo '--- certificates now present ---'
        sudo ls -1 /etc/letsencrypt/live/ 2>/dev/null | grep -v README || echo '(none)'
        [ -z \"\$skipped\" ] || echo \"STILL MISSING:\$skipped\"
    "
fi

if $DO_NGINX; then
    log "Restoring /etc/nginx from the backup"
    # nginx.conf comes across too, not just the sites: it carries the tuning the
    # Artemis relay ceiling depends on (worker_rlimit_nofile 65536,
    # worker_connections 16384 — EG-506). Of the sites, only the three the
    # platform owns; the old host also served LibreChat on its bare IP and a
    # default site, neither of which belongs here.
    #
    # A site is enabled only once its certificate exists. Each restored config
    # opens with `listen 443 ssl` and a path under /etc/letsencrypt/live, so
    # enabling one without its certificate fails `nginx -t` and takes the whole
    # server down — including the names that were ready.
    vm "
        cd \$HOME
        rm -rf nginx-restore && mkdir nginx-restore
        zstd -dc nginx-${BACKUP_DATE}.tar.zst | tar -x -C nginx-restore
        sudo cp nginx-restore/etc/nginx/nginx.conf /etc/nginx/nginx.conf
        held=''
        for s in playchess2earn.com api.playchess2earn.com livekit.playchess2earn.com; do
            sudo cp nginx-restore/etc/nginx/sites-available/\$s /etc/nginx/sites-available/\$s
            if sudo test -f /etc/letsencrypt/live/\$s/fullchain.pem; then
                sudo ln -sf /etc/nginx/sites-available/\$s /etc/nginx/sites-enabled/\$s
                echo \"\$s: enabled\"
            else
                sudo rm -f /etc/nginx/sites-enabled/\$s
                held=\"\$held \$s\"
                echo \"\$s: held back — no certificate yet (config is in sites-available)\"
            fi
        done
        sudo rm -f /etc/nginx/sites-enabled/default
        sudo nginx -t
        sudo systemctl reload nginx || sudo systemctl restart nginx
        systemctl is-active nginx
        [ -z \"\$held\" ] || echo \"NOT SERVED YET:\$held\"
    "
    if [[ -n "$DOMAIN" ]]; then
        log "Renaming the restored sites to $DOMAIN"
        vm "
            for s in playchess2earn.com api.playchess2earn.com livekit.playchess2earn.com; do
                sudo sed -i 's|playchess2earn\\.com|${DOMAIN}|g' /etc/nginx/sites-available/\$s
            done
            sudo nginx -t && sudo systemctl reload nginx
        "
    fi
fi

if $DO_UP; then
    log "First boot — building and starting the stack"
    # Not scripts/deploy.sh: that one pulls, dumps, raises the maintenance wall
    # and plays the canary, all of which assume a stack that is already running.
    # Use it for every update after this one.
    vm "
        cd \$HOME/playchess2earn-back
        git submodule update --init --recursive
        docker network inspect pc2e_edge >/dev/null 2>&1 || docker network create pc2e_edge
        grep -q '^COMPOSE_FILE=.*docker-compose.prod.yml' .env || { echo 'COMPOSE_FILE does not name the prod overlay' >&2; exit 1; }
        docker compose config >/dev/null && echo 'merged config is valid'
        docker compose up -d --build
    "
    log "Waiting for both replicas"
    vm "
        cd \$HOME/playchess2earn-back
        for i in \$(seq 1 60); do
            n=\$(docker compose ps -q pc2e | wc -l)
            ok=0
            for idx in \$(seq 1 \$n); do
                if docker compose exec -T --index \$idx pc2e wget -qO- http://127.0.0.1:8080/actuator/health/readiness 2>/dev/null | grep -q '\"UP\"'; then
                    ok=\$((ok+1))
                fi
            done
            if [[ \$n -gt 0 && \$ok -eq \$n ]]; then echo \"all \$n replica(s) UP\"; exit 0; fi
            sleep 10
        done
        echo 'not ready after 10 minutes — docker compose logs --tail=200 pc2e' >&2
        exit 1
    "
    log "Done — check https://${DOMAIN:-playchess2earn.com}"
fi
