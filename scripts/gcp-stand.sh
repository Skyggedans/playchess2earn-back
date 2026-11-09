#!/usr/bin/env bash
#
# The Google Cloud trial stand: one VM that runs the production compose set
# unchanged, paid for out of the $300 / 90-day free trial.
#
# Why one VM and not managed services: the prod overlay keeps Postgres, Redis
# and the Artemis HA pair in Docker, and nothing in the stack has a managed
# equivalent worth renting for 90 days (there is no managed Artemis anywhere,
# and Cloud SQL alone would eat a quarter of the credit). Recordings — Egress
# and MinIO — stay behind their profiles, so no object store is needed either.
# The stand therefore rehearses production rather than approximating it: the
# same docker-compose.yml + docker-compose.prod.yml, driven by scripts/deploy.sh.
#
# The trial caps a project at 8 vCPU per region and will not grant an increase,
# so e2-standard-8 (8 vCPU / 32 GB) is both the right size and the ceiling:
# the whole stack needs ~15 GB at rest and the image build needs several more.
# There is no room for a second VM — plan the engine pool on this one.
#
# Usage, from anywhere:
#   scripts/gcp-stand.sh create            # reserve the IP, open the ports, make the VM
#   scripts/gcp-stand.sh create --spot     # ...as a Spot VM (cheaper, preemptible)
#   scripts/gcp-stand.sh ip                # print the stand's public address
#   scripts/gcp-stand.sh ssh               # open a shell on it
#   scripts/gcp-stand.sh stop              # stop the VM (the disk and IP keep billing)
#   scripts/gcp-stand.sh start             # bring it back
#   scripts/gcp-stand.sh destroy           # delete the VM, the IP and the firewall rules
#   scripts/gcp-stand.sh <cmd> --dry-run   # print the gcloud calls, change nothing
#
# Environment it reads (all optional): GCP_PROJECT (default: gcloud's current
# project), GCP_REGION / GCP_ZONE (default europe-west4 / europe-west4-a),
# STAND_NAME (default pc2e-stand), STAND_MACHINE (default e2-standard-8),
# STAND_DISK_GB (default 100), STAND_RTC_START / STAND_RTC_END (the LiveKit
# media range the firewall opens; default 50000-50019).
#
# After `create`, see docs/gcp-stand.md for the DNS records, the .env delta and
# the bring-up sequence.
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$CHECKOUT"

NAME="${STAND_NAME:-pc2e-stand}"
MACHINE="${STAND_MACHINE:-e2-standard-8}"
DISK_GB="${STAND_DISK_GB:-100}"
REGION="${GCP_REGION:-europe-west4}"
ZONE="${GCP_ZONE:-${REGION}-a}"
TAG="$NAME"
IP_NAME="${NAME}-ip"
# The RTC range the prod overlay hands LiveKit; the firewall must match it or
# ICE completes and media stalls. A local .env wins over the example, so that
# widening the range (the default is only 20 ports, i.e. 20 concurrent media
# sessions) and re-running `create` opens the ports that were actually widened.
# This script runs from a workstation, not from the stand, so the local .env is
# the dev one and usually says nothing about the RTC range — hence the fallback
# chain: STAND_RTC_* first (the explicit override, for when the range on the VM
# was widened), then .env, then .env.example, then the compose default. A
# missing key is not an error: `|| true` keeps the empty result from killing the
# script under `set -e`.
rtc_value() {
    local key="$1" file value
    for file in .env .env.example; do
        [[ -f "$file" ]] || continue
        value="$(grep -E "^${key}=" "$file" 2>/dev/null | tail -1 | cut -d= -f2 | tr -d '"' || true)"
        if [[ -n "$value" ]]; then
            echo "$value"
            return 0
        fi
    done
}
RTC_START="${STAND_RTC_START:-$(rtc_value LIVEKIT_RTC_PORT_RANGE_START || true)}"
RTC_END="${STAND_RTC_END:-$(rtc_value LIVEKIT_RTC_PORT_RANGE_END || true)}"
RTC_START="${RTC_START:-50000}"
RTC_END="${RTC_END:-50019}"

DRY_RUN=false
SPOT=false
CMD=""

usage() { sed -n '2,36p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        create|ip|ssh|start|stop|destroy) CMD="$1" ;;
        --spot) SPOT=true ;;
        --dry-run) DRY_RUN=true ;;
        -h|--help) usage ;;
        *) echo "unknown argument: $1" >&2; usage 2 ;;
    esac
    shift
done
[[ -n "$CMD" ]] || usage 2

log()  { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31mABORT:\033[0m %s\n' "$*" >&2; exit 1; }
run()  { printf '   $ %s\n' "$*"; if ! $DRY_RUN; then "$@"; fi; }

command -v gcloud >/dev/null || die "gcloud is not installed — https://cloud.google.com/sdk/docs/install"

PROJECT="${GCP_PROJECT:-$(gcloud config get-value project 2>/dev/null)}"
[[ -n "$PROJECT" && "$PROJECT" != "(unset)" ]] || die "no project — run: gcloud config set project <id>, or set GCP_PROJECT"

G=(gcloud --project="$PROJECT" --quiet)

# `gcloud ... describe` is the existence test; it is read-only, so it runs even
# under --dry-run (the callers only branch on its result).
exists() { "${G[@]}" "$@" >/dev/null 2>&1; }

stand_ip() {
    "${G[@]}" compute addresses describe "$IP_NAME" --region="$REGION" --format='value(address)' 2>/dev/null
}

case "$CMD" in

create)
    log "Stand $NAME — $MACHINE in $ZONE, project $PROJECT"
    $SPOT && echo "   provisioning model: SPOT (preemptible; the VM stops, the disk survives)"

    log "Enabling the Compute Engine API (no-op if already on)"
    run "${G[@]}" services enable compute.googleapis.com

    log "Reserving a static external address"
    if exists compute addresses describe "$IP_NAME" --region="$REGION"; then
        echo "   $IP_NAME already exists"
    else
        run "${G[@]}" compute addresses create "$IP_NAME" --region="$REGION"
    fi

    # Two rules, both scoped to the stand's network tag so nothing else in the
    # project inherits them. 80/443 is the host nginx (TLS) in front of Traefik
    # and the web frontend; 7881/TCP is LiveKit's ICE-over-TCP fallback and the
    # UDP range is its media. The GCE external address is 1:1 NAT — it never
    # appears on the NIC — which is exactly why the overlay advertises it with
    # `node_ip` and leaves `use_external_ip: false`.
    log "Opening the ports"
    if exists compute firewall-rules describe "${NAME}-web"; then
        echo "   ${NAME}-web already exists"
    else
        run "${G[@]}" compute firewall-rules create "${NAME}-web" \
            --allow=tcp:80,tcp:443 --target-tags="$TAG" --source-ranges=0.0.0.0/0 \
            --description="pc2e stand: host nginx (TLS) and the ACME http-01 challenge"
    fi
    if exists compute firewall-rules describe "${NAME}-livekit"; then
        echo "   ${NAME}-livekit already exists"
    else
        run "${G[@]}" compute firewall-rules create "${NAME}-livekit" \
            --allow="tcp:7881,udp:${RTC_START}-${RTC_END}" --target-tags="$TAG" --source-ranges=0.0.0.0/0 \
            --description="pc2e stand: LiveKit TCP-ICE fallback and WebRTC media"
    fi

    log "Creating the VM"
    if exists compute instances describe "$NAME" --zone="$ZONE"; then
        warn "instance $NAME already exists in $ZONE — nothing to create"
    else
        args=(
            compute instances create "$NAME"
            --zone="$ZONE"
            --machine-type="$MACHINE"
            --image-family=ubuntu-2404-lts-amd64
            --image-project=ubuntu-os-cloud
            --boot-disk-size="${DISK_GB}GB"
            --boot-disk-type=pd-balanced
            --tags="$TAG"
            --metadata-from-file=startup-script=deploy/gcp-stand/startup.sh
        )
        # Under --dry-run the address was never created, so there is nothing to
        # attach; the VM would then come up on an ephemeral address instead.
        reserved="$(stand_ip)" || true
        if [[ -n "${reserved:-}" ]]; then
            args+=(--address="$reserved")
        else
            warn "no reserved address yet — the VM would get an ephemeral one"
        fi
        # On a Spot VM the default termination action is already `stop`, but say
        # it: `delete` would take the boot disk, and with it the database, the
        # checkouts and the certificates.
        $SPOT && args+=(--provisioning-model=SPOT --instance-termination-action=STOP)
        run "${G[@]}" "${args[@]}"
    fi

    IP="$(stand_ip)"
    log "Done — the stand is at ${IP:-<pending>}"
    cat <<NEXT

Next, in order (docs/gcp-stand.md has the detail):

  1. DNS — point these at $IP, then wait for them to resolve:
       api.stand.playchess2earn.com
       stand.playchess2earn.com
       livekit.stand.playchess2earn.com
  2. Shell in and wait for the startup script to finish:
       scripts/gcp-stand.sh ssh
       cloud-init status --wait && docker compose version
  3. Clone both checkouts side by side (the deploy script expects
     WEB_CHECKOUT=../playchess2earn), copy deploy/gcp-stand/env.gcp.example
     to .env in the backend checkout and fill it in — LIVEKIT_NODE_IP=$IP.
  4. Put the TLS terminator up: deploy/gcp-stand/nginx.conf + certbot.
  5. Bring the stack up with the normal path:
       scripts/deploy.sh --web

Stop it whenever it is idle — that is what keeps the trial inside \$300:
  scripts/gcp-stand.sh stop
NEXT
    ;;

ip)
    IP="$(stand_ip)" || true
    [[ -n "${IP:-}" ]] || die "no reserved address $IP_NAME in $REGION — run: $0 create"
    echo "$IP"
    ;;

ssh)
    exec "${G[@]}" compute ssh "$NAME" --zone="$ZONE"
    ;;

start)
    log "Starting $NAME"
    run "${G[@]}" compute instances start "$NAME" --zone="$ZONE"
    ;;

stop)
    # The boot disk and the reserved address keep billing while the VM is off
    # (~$10 and ~$7 a month at 100 GB) — stopping saves the compute, which is
    # ~95 % of the cost.
    log "Stopping $NAME"
    run "${G[@]}" compute instances stop "$NAME" --zone="$ZONE"
    ;;

destroy)
    warn "this deletes the VM, its boot disk (database included), the reserved address and the firewall rules"
    if ! $DRY_RUN; then
        read -r -p "type the stand name ($NAME) to confirm: " confirm
        [[ "$confirm" == "$NAME" ]] || die "not confirmed"
    fi
    run "${G[@]}" compute instances delete "$NAME" --zone="$ZONE"
    run "${G[@]}" compute firewall-rules delete "${NAME}-web"
    run "${G[@]}" compute firewall-rules delete "${NAME}-livekit"
    run "${G[@]}" compute addresses delete "$IP_NAME" --region="$REGION"
    log "Gone"
    ;;

esac
