#!/usr/bin/env bash
#
# Production deploy for the backend stack, as one command.
#
# The sequence is the one on the Confluence page "Production Setup — 7.
# Deploying Updates & Rollback": pull, refresh the submodule, pre-flight the
# merged compose config, keep a rollback tag, build (never through a pipe),
# dump the database when the pull brought migrations, raise the maintenance
# wall (optional), recreate, wait for every replica to report readiness, play
# the canary game (scripts/canary.sh — two service accounts, three moves and a
# resignation over STOMP; a failure rolls the images back), lower the wall,
# restart the frontend nginx (it resolves `pc2e` once at start), and verify the
# release through the public API.
#
# Usage, from anywhere:
#   scripts/deploy.sh                 # update the backend
#   scripts/deploy.sh --maintenance   # …behind the maintenance wall (needs PC2E_ADMIN_TOKEN)
#   scripts/deploy.sh --web           # …and rebuild + restart the web frontend as well
#   scripts/deploy.sh --no-canary     # …without the canary game (and without its rollback)
#   scripts/deploy.sh --dry-run       # print what would run; only read-only checks execute
#   scripts/deploy.sh --rollback <tag>  # put a previous image back (tags are printed by every deploy)
#   scripts/deploy.sh --test          # the test-money site (pc2e-test, .env.test) on the images deployed now
#
# Environment / .env keys it reads: COMPOSE_FILE (defaults to the prod file
# set), API_DOMAIN (default api.playinchess.com), BACKUP_DIR (default
# /var/backups/pc2e), WEB_CHECKOUT (default ../playchess2earn), PC2E_ADMIN_TOKEN
# (only with --maintenance), SERVICE_ACCOUNTS (the canary's two accounts; unset
# = the canary is skipped with a warning).
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$CHECKOUT"

PROD_FILES="docker-compose.yml:docker-compose.prod.yml"
DRY_RUN=false
MAINTENANCE=false
WEB=false
FORCE=false
SKIP_BUILD=false
ALWAYS_BACKUP=false
CANARY=true
ROLLBACK_TAG=""
TEST_SITE=false
# Kept for a re-exec once the pull has replaced this script (see below).
ORIGINAL_ARGS=("$@")

usage() { sed -n '2,28p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        --dry-run) DRY_RUN=true ;;
        --maintenance) MAINTENANCE=true ;;
        --web) WEB=true ;;
        --force) FORCE=true ;;
        --skip-build) SKIP_BUILD=true ;;
        --always-backup) ALWAYS_BACKUP=true ;;
        --no-canary) CANARY=false ;;
        --rollback) shift; ROLLBACK_TAG="${1:?--rollback needs a tag}" ;;
        --test) TEST_SITE=true ;;
        -h|--help) usage ;;
        *) echo "unknown option: $1" >&2; usage 2 ;;
    esac
    shift
done

log()  { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33mWARN:\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[1;31mABORT:\033[0m %s\n' "$*" >&2; exit 1; }
run()  { printf '   $ %s\n' "$*"; if ! $DRY_RUN; then "$@"; fi; }

# A key from the host .env, without exporting the whole file.
env_value() { grep -E "^$1=" .env 2>/dev/null | tail -1 | cut -d= -f2- | tr -d '"' || true; }

# --- The test-money site (EG-853) ------------------------------------------------
# test.playinchess.com: compose project pc2e-test, docker-compose.test-site.yml,
# .env.test, keys in secrets-test/. It runs the backend and engine images the
# real site runs now (same checkout, same commit: this script builds them, the
# test site only reuses them) and builds only its own web image, with
# CONFIG_TARGET=test. No pull, no canary, no maintenance wall, no dump: its
# database holds test money only. It never touches a container, a network or a
# volume of the real site, and never reads .env.
deploy_test_site() {
    local env_file=.env.test port_api port_web web_checkout deadline

    if [[ ! -f "$env_file" ]]; then
        $DRY_RUN || die "$env_file is missing: copy deploy/gcp-stand/env.test.example to $CHECKOUT/$env_file (mode 660, group pc2e) and fill it"
        warn "$env_file is missing; the dry run reads deploy/gcp-stand/env.test.example instead"
        env_file=deploy/gcp-stand/env.test.example
    else
        # Group pc2e reads it (the CI runner deploys as gitlab-runner, a member,
        # as it does with .env); nobody else may.
        [[ -z "$(find "$env_file" -maxdepth 0 -perm -o=r)" ]] || die "$env_file is world-readable: chmod 660 $env_file"
        [[ -d secrets-test ]] || die "secrets-test/ is missing: the testnet mnemonic and hot keys live there, one file each (env.test.example)"
        [[ -z "$(find secrets-test -perm -o=r)" ]] || die "secrets-test/ has world-readable entries: chmod 750 secrets-test && chmod 440 secrets-test/*"
    fi
    # The guard in the app refuses a mismatch with the database too; this
    # refuses it before anything is started.
    grep -qx 'CRYPTO_NETWORK_MODE=TESTNET' "$env_file" || die "$env_file must say CRYPTO_NETWORK_MODE=TESTNET: the test site never carries real money"
    grep -qx 'COMPOSE_PROJECT_NAME=pc2e-test' "$env_file" || die "$env_file must say COMPOSE_PROJECT_NAME=pc2e-test"
    # The real site's buckets, which the S3 keys may be able to write: the
    # public one and the private one are application.yml's defaults, and the
    # private one holds real KYC.
    for bucket in S3_PUBLIC_BUCKET S3_PRIVATE_BUCKET; do
        case "$(grep -E "^$bucket=" "$env_file" | tail -1 | cut -d= -f2-)" in
            ''|playinchess-public-files|playinchess-private-files|playchess2earn|pc2e-stand-private-files) die "$env_file must set $bucket to a bucket of the test site's own, never the real site's" ;;
        esac
    done

    test_value() { grep -E "^$1=" "$env_file" | tail -1 | cut -d= -f2-; }
    port_api="$(test_value TEST_API_PORT)"
    port_web="$(test_value TEST_WEB_PORT)"
    web_checkout="$(test_value WEB_CHECKOUT)"
    web_checkout="${web_checkout:-../playchess2earn-front}"

    # -f and -p pin the file set and the project: a COMPOSE_FILE in the
    # environment (the real site's) is ignored when -f is given.
    tc() { TEST_ENV_FILE="$env_file" docker compose -p pc2e-test --env-file "$env_file" -f docker-compose.test-site.yml "$@"; }

    log "Test site: pre-flight the compose config (project pc2e-test, $env_file)"
    tc config -q || die "docker compose config failed for the test site (a :?missing variable in $env_file?)"
    ! tc config 2>/dev/null | grep -q 'pc2e_edge' || die "the test site's config joins pc2e_edge, where pc2e is the real backend"

    for image in "${TEST_PC2E_IMAGE:-playchess2earn-back-pc2e:latest}" "${TEST_ENGINE_IMAGE:-playchess2earn-back-analysis-engine:latest}"; do
        docker image inspect "$image" >/dev/null 2>&1 || $DRY_RUN || die "no image $image: deploy the real site first (scripts/deploy.sh), the test site runs its images"
    done

    [[ -d "$web_checkout" ]] || $DRY_RUN || die "no front checkout at $web_checkout (WEB_CHECKOUT in $env_file)"
    # Built under a candidate tag and promoted only once checked: a front
    # checkout from before CONFIG_TARGET existed builds the PROD config without
    # a word, and `latest` must never point at a test site calling the real API.
    log "Test site: build the web image with CONFIG_TARGET=test ($web_checkout)"
    TEST_WEB_TAG=candidate BUILD_ID="$(git -C "$web_checkout" rev-parse --short HEAD 2>/dev/null || echo dev)" run tc build test-web
    log "Test site: the bundle must call test-api.playinchess.com"
    run docker run --rm --entrypoint grep pc2e-test-web:candidate -q 'test-api.playinchess.com' /usr/share/nginx/html/main.dart.js
    run docker tag pc2e-test-web:candidate pc2e-test-web:latest

    log "Test site: start or recreate what changed"
    run tc up -d --remove-orphans

    if ! $DRY_RUN; then
        log "Test site: wait for the backend's readiness"
        deadline=$((SECONDS + 420))
        until tc exec -T test-api wget -qO- http://127.0.0.1:8080/actuator/health/readiness 2>/dev/null | grep -q '"UP"'; do
            if tc logs --since 10m test-api 2>/dev/null | grep -qE 'APPLICATION FAILED TO START|Application run failed'; then
                tc logs --since 10m test-api | grep -B2 -A20 -E 'APPLICATION FAILED TO START|Application run failed' | tail -40
                die "the test backend failed to start; see the log above"
            fi
            [[ $SECONDS -lt $deadline ]] || die "the test backend is not ready after 7 minutes: docker compose -p pc2e-test logs test-api"
            sleep 5
        done
    fi

    log "Test site: restart its nginx so \`pc2e\` re-resolves to the new backend"
    run tc restart test-web

    log "Test site: verify on loopback"
    if ! $DRY_RUN; then
        curl -fsS "http://127.0.0.1:${port_api:-19080}/crypto/network" | grep -q '"TESTNET"' \
            || die "GET /crypto/network on the test backend does not answer TESTNET"
        curl -fsS -o /dev/null "http://127.0.0.1:${port_web:-19000}/" || die "the test web does not answer on 127.0.0.1:${port_web:-19000}"
        echo "   the test backend answers TESTNET; the test web answers"
    fi

    log "Test site deployed at $(git rev-parse --short HEAD)"
}

if $TEST_SITE; then
    [[ -z "$ROLLBACK_TAG" ]] || die "--test takes no --rollback: redeploy the real site's tag, then --test"
    deploy_test_site
    exit 0
fi

# --- The file-set guard --------------------------------------------------------
# A bare `docker compose` in this directory auto-loads docker-compose.override.yml
# — the dev merge: SPRING_PROFILES_ACTIVE=dev, Anvil keys, money enforcement on,
# Postgres and Redis published. COMPOSE_FILE pins the production set; this
# script refuses to run with anything else.
if [[ -z "${COMPOSE_FILE:-}" ]]; then
    COMPOSE_FILE="$(env_value COMPOSE_FILE)"
fi
if [[ -z "$COMPOSE_FILE" ]]; then
    warn "COMPOSE_FILE is not set in .env; using $PROD_FILES for this run. Add it to .env so plain 'docker compose' is safe too."
    COMPOSE_FILE="$PROD_FILES"
fi
export COMPOSE_FILE
[[ "$COMPOSE_FILE" == *docker-compose.prod.yml* ]] || die "COMPOSE_FILE=$COMPOSE_FILE does not include docker-compose.prod.yml"
[[ "$COMPOSE_FILE" == *override* ]] && die "COMPOSE_FILE=$COMPOSE_FILE includes the dev override"

API_DOMAIN="${API_DOMAIN:-$(env_value API_DOMAIN)}"
API_DOMAIN="${API_DOMAIN:-api.playinchess.com}"
BACKUP_DIR="${BACKUP_DIR:-$(env_value BACKUP_DIR)}"
BACKUP_DIR="${BACKUP_DIR:-/var/backups/pc2e}"
WEB_CHECKOUT="${WEB_CHECKOUT:-$(env_value WEB_CHECKOUT)}"
WEB_CHECKOUT="${WEB_CHECKOUT:-$CHECKOUT/../playchess2earn}"
PROJECT="$(docker compose config --format json 2>/dev/null | jq -r .name 2>/dev/null || basename "$CHECKOUT")"
IMAGE_APP="${PROJECT}-pc2e"
IMAGE_ENGINE="${PROJECT}-analysis-engine"

# --- Readiness of every pc2e replica ---------------------------------------------
# pc2e has no Docker healthcheck and Traefik routes to a container the moment it
# runs, so the only trustworthy signal is Boot's readiness group inside each
# replica. The JRE image is alpine: busybox wget, no curl.
wait_ready() {
    local deadline=$((SECONDS + 420)) ids n i
    while true; do
        mapfile -t ids < <(docker compose ps -q pc2e)
        n=${#ids[@]}
        if [[ $n -gt 0 ]]; then
            local ok=0
            for ((i = 1; i <= n; i++)); do
                if docker compose exec -T --index "$i" pc2e wget -qO- http://127.0.0.1:8080/actuator/health/readiness 2>/dev/null | grep -q '"UP"'; then
                    ok=$((ok + 1))
                fi
            done
            if [[ $ok -eq $n ]]; then
                echo "   all $n pc2e replica(s) report readiness UP"
                return 0
            fi
        fi
        if docker compose logs --since 10m pc2e 2>/dev/null | grep -qE 'APPLICATION FAILED TO START|Application run failed'; then
            docker compose logs --since 10m pc2e | grep -B2 -A20 -E 'APPLICATION FAILED TO START|Application run failed' | tail -40
            die "a pc2e replica failed to start — see the log above; roll back with: $0 --rollback <tag>"
        fi
        [[ $SECONDS -lt $deadline ]] || die "pc2e not ready after 7 minutes; inspect: docker compose logs -f --tail=200 pc2e"
        sleep 5
    done
}

maintenance() {
    local action="$1" token="${PC2E_ADMIN_TOKEN:-}" ends_at body
    [[ -n "$token" ]] || die "--maintenance needs PC2E_ADMIN_TOKEN (mint it BEFORE raising the wall; /auth/login is walled)"
    if [[ "$action" == raise ]]; then
        ends_at="$(date -u -d '+20 minutes' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -v+20M +%Y-%m-%dT%H:%M:%SZ)"
        body="{\"endsAt\":\"$ends_at\",\"note\":\"Deploying an update\"}"
        run curl -fsS -X POST "https://$API_DOMAIN/admin/maintenance" -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -d "$body" -o /dev/null
    else
        run curl -fsS -X DELETE "https://$API_DOMAIN/admin/maintenance" -H "Authorization: Bearer $token" -o /dev/null
    fi
}

verify_release() {
    local body
    log "Verify through the public API (twice — curl carries no sticky cookie, so both replicas answer)"
    for _ in 1 2; do
        if body="$(curl -fsS --max-time 10 "https://$API_DOMAIN/" 2>/dev/null)"; then
            echo "   $(jq -c '{profiles,buildTime,startedAt}' <<<"$body")"
            [[ "$(jq -r '.profiles|length' <<<"$body")" == "0" ]] || die "an active Spring profile is set in production — the dev override leaked"
        else
            warn "https://$API_DOMAIN/ not reachable from this host; checking a replica directly"
            docker compose exec -T --index 1 pc2e wget -qO- http://127.0.0.1:8080/ | jq -c '{profiles,buildTime,startedAt}'
            break
        fi
    done
}

# --- Canary --------------------------------------------------------------------
# The service accounts act behind the maintenance wall, but nobody logs in
# behind it: the tokens are taken BEFORE the wall goes up, on the build that is
# still running, and handed to the game AFTER the new one is ready.
CANARY_TOKEN_A="${CANARY_TOKEN_A:-}"
CANARY_TOKEN_B="${CANARY_TOKEN_B:-}"

canary_login() {
    $CANARY || return 0
    local accounts; accounts="$(env_value SERVICE_ACCOUNTS)"
    if [[ -z "$accounts" ]]; then
        warn "SERVICE_ACCOUNTS is not set in .env — no canary game after this deploy (see docs/deploy-canary.md)"
        CANARY=false
        return 0
    fi
    if $DRY_RUN; then
        echo "   would log the two service accounts in at https://$API_DOMAIN/auth/login and keep their tokens for the canary"
        return 0
    fi
    local entry email password token n=0
    IFS=',' read -r -a entries <<<"$accounts"
    for entry in "${entries[@]}"; do
        email="${entry%%:*}"; password="${entry#*:}"
        # The password goes through stdin, not the command line.
        token="$(curl -fsS --max-time 10 -X POST "https://$API_DOMAIN/auth/login" -H 'Content-Type: application/json'             --data @- <<<"$(jq -cn --arg u "$email" --arg p "$password" '{username:$u,password:$p}')" | jq -r '.accessToken // empty')" || token=""
        if [[ -z "$token" ]]; then
            warn "canary account $email cannot log in on the running build (first deploy of the accounts, or a wrong password) — no canary game this time"
            CANARY=false
            return 0
        fi
        n=$((n + 1))
        if [[ $n -eq 1 ]]; then CANARY_TOKEN_A="$token"; else CANARY_TOKEN_B="$token"; break; fi
    done
    [[ -n "$CANARY_TOKEN_B" ]] || { warn "SERVICE_ACCOUNTS needs two accounts — no canary game this time"; CANARY=false; }
    export CANARY_TOKEN_A CANARY_TOKEN_B
}

# Plays the game against the fresh replicas; returns its exit code.
canary_play() {
    if $DRY_RUN; then
        echo "   would play the canary game: scripts/canary.sh --base https://$API_DOMAIN"
        return 0
    fi
    TOKEN_A="$CANARY_TOKEN_A" TOKEN_B="$CANARY_TOKEN_B" scripts/canary.sh --base "https://$API_DOMAIN"
}

# The MinIO image runs as uid 65532, not root (EG-885: MinIO publishes no
# images any more, compose runs Chainguard's build). A minio_data the old root
# image wrote, or one Docker would create root-owned at `up`, is handed over
# through the image itself so no sudo is needed — the equivalent of
# `sudo chown -R 65532:65532 minio_data`. Idempotent: an owner already 65532
# skips it. Called before EVERY `docker compose up`, the rollback's included:
# a MinIO started on a root-owned directory crash-loops until it is fixed
# (EG-888 — ten minutes of it during EG-885's rollout).
prepare_minio_data() {
    local minio_uid=65532 minio_image
    if [[ ! -d minio_data ]]; then
        run mkdir minio_data
    fi
    if $DRY_RUN || [[ "$(stat -c %u minio_data)" != "$minio_uid" ]]; then
        minio_image="$(docker compose config --format json | jq -r '.services.minio.image')"
        log "Hand minio_data to the MinIO image's user ($minio_uid:$minio_uid)"
        run docker run --rm --user 0 --entrypoint chown -v "$CHECKOUT/minio_data:/data" "$minio_image" -R "$minio_uid:$minio_uid" /data
    fi
}

# --- Rollback ---------------------------------------------------------------------
if [[ -n "$ROLLBACK_TAG" ]]; then
    log "Rollback to image tag $ROLLBACK_TAG"
    docker image inspect "$IMAGE_APP:$ROLLBACK_TAG" >/dev/null 2>&1 || die "no image $IMAGE_APP:$ROLLBACK_TAG (docker images $IMAGE_APP)"
    run docker tag "$IMAGE_APP:$ROLLBACK_TAG" "$IMAGE_APP:latest"
    if docker image inspect "$IMAGE_ENGINE:$ROLLBACK_TAG" >/dev/null 2>&1; then
        run docker tag "$IMAGE_ENGINE:$ROLLBACK_TAG" "$IMAGE_ENGINE:latest"
    fi
    warn "migrations applied by the newer build stay applied; Flyway ignores future versions but the old code must tolerate the schema"
    prepare_minio_data
    run docker compose up -d --no-build
    $DRY_RUN || wait_ready
    if [[ -n "$CANARY_TOKEN_A" ]]; then
        log "Canary game on the rolled-back build (informational)"
        canary_play || warn "the canary fails on the rolled-back build as well — the problem is not the release"
    fi
    if $MAINTENANCE; then
        log "Lower the maintenance wall"
        maintenance lower
    fi
    $DRY_RUN || verify_release
    exit 0
fi

# --- Deploy -----------------------------------------------------------------------
$DRY_RUN && warn "dry run: only read-only checks execute"
log "Checkout $CHECKOUT (compose project '$PROJECT', COMPOSE_FILE=$COMPOSE_FILE)"

if [[ -n "$(git status --porcelain --untracked-files=no)" ]]; then
    $FORCE || die "the checkout has local modifications (git status); images are built from the working tree. Commit or stash, or --force"
    warn "deploying with local modifications (--force)"
fi

# Set when this run is the re-exec below: the sha deployed before the pull.
OLD_SHA="${PC2E_DEPLOY_OLD_SHA:-$(git rev-parse --short HEAD)}"

log "Pull main and refresh the scalachess-wrapper submodule"
run git pull --ff-only origin main
run git submodule update --init --recursive
NEW_SHA="$(git rev-parse --short HEAD)"
test -s scalachess-wrapper/build.sbt || die "scalachess-wrapper submodule is empty — the image build would fail"

# Bash keeps reading the file it was started on, and git replaced it under a
# new inode: without this, the steps the pull just brought (EG-885's minio_data
# handover, for one) would first run on the NEXT deploy (EG-888). Once only:
# the re-exec carries the old sha, so its rollback tag and migration diff are
# this deploy's.
if ! $DRY_RUN && [[ -z "${PC2E_DEPLOY_OLD_SHA:-}" ]] && ! git diff --quiet "$OLD_SHA" "$NEW_SHA" -- scripts/deploy.sh; then
    log "The pull changed scripts/deploy.sh; continuing as the new script"
    PC2E_DEPLOY_OLD_SHA="$OLD_SHA" exec "$CHECKOUT/scripts/deploy.sh" ${ORIGINAL_ARGS[@]+"${ORIGINAL_ARGS[@]}"}
fi

log "Pre-flight the merged compose config"
docker compose config -q || die "docker compose config failed (a :?missing variable or a broken file)"
RENDERED="$(docker compose config 2>/dev/null)"
if grep -q 'devkey' <<<"$RENDERED"; then
    $FORCE || die "LIVEKIT_KEY/LIVEKIT_SECRET are unset — the SFU would use the public dev key pair (set them in .env, or --force)"
fi
if grep -qE 'ARTEMIS_PASSWORD: guest|STOMP_RELAY_PASS: guest' <<<"$RENDERED"; then
    warn "STOMP_RELAY_USER/PASS are the guest/guest defaults"
fi
if grep -q 'REQUEST_LOG_LEVEL: DEBUG' <<<"$RENDERED"; then
    warn "REQUEST_LOG_LEVEL is DEBUG — request bodies (passwords, tokens) go to the container log; set REQUEST_LOG_LEVEL=INFO"
fi
if grep -q 'SPRING_PROFILES_ACTIVE' <<<"$RENDERED"; then
    die "SPRING_PROFILES_ACTIVE reaches pc2e — the dev override is in the file set"
fi
# MinIO always runs in production (it holds identity documents, EG-885) and
# the prod overlay refuses an unset root pair, so `config -q` above already
# died on one. This catches the pair set to the image's default by hand.
if grep -q 'MINIO_ROOT_PASSWORD: minioadmin' <<<"$RENDERED"; then
    $FORCE || die "MINIO_ROOT_USER/PASSWORD are still minioadmin (set them in .env, or --force)"
fi
prepare_minio_data

log "Keep rollback tags for the images currently deployed ($OLD_SHA)"
for image in "$IMAGE_APP" "$IMAGE_ENGINE"; do
    if docker image inspect "$image:latest" >/dev/null 2>&1; then
        run docker tag "$image:latest" "$image:$OLD_SHA"
    else
        warn "$image:latest does not exist yet (first deploy?)"
    fi
done

if ! $SKIP_BUILD; then
    log "Build pc2e and analysis-engine (unpiped; a failed build stops here)"
    run docker compose build pc2e analysis-engine
fi

MIGRATIONS="$(git diff --name-only "$OLD_SHA" "$NEW_SHA" -- src/main/resources/db/migration src/main/kotlin/db/migration 2>/dev/null || true)"
if [[ -n "$MIGRATIONS" || "$ALWAYS_BACKUP" == true ]]; then
    log "Dump the database before recreating (new migration files: ${MIGRATIONS:-none, --always-backup})"
    [[ -n "$MIGRATIONS" ]] && printf '   %s\n' $MIGRATIONS
    DUMP="$BACKUP_DIR/chess-$(date +%F-%H%M)-pre-$NEW_SHA.dump"
    if ! $DRY_RUN; then
        mkdir -p "$BACKUP_DIR"
        docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -Fc chess' > "$DUMP"
        [[ -s "$DUMP" ]] || die "pg_dump produced an empty file"
        echo "   $DUMP ($(du -h "$DUMP" | cut -f1))"
    else
        echo "   would write $DUMP"
    fi
else
    echo "   no new migration files between $OLD_SHA and $NEW_SHA; skipping the dump (use --always-backup to force one)"
fi

if $CANARY; then
    log "Canary: log the service accounts in on the running build"
    canary_login
fi

if $MAINTENANCE; then
    log "Raise the maintenance wall (records a window, so the stale-game sweep does not blame players)"
    maintenance raise
fi

log "Recreate changed services (both pc2e replicas restart together)"
run docker compose up -d

if ! $DRY_RUN; then
    log "Wait for readiness on every replica"
    wait_ready
    echo "   Flyway: $(docker compose logs --since 15m pc2e 2>/dev/null | grep -oE 'Successfully (validated|applied) [0-9]+ migrations?[^,]*|Schema "public" is up to date' | sort -u | tr '\n' ';')"
fi

if $CANARY; then
    log "Canary: play a game on the new build (behind the wall, if one is up)"
    if ! canary_play; then
        warn "the canary game failed on $NEW_SHA — rolling back to $OLD_SHA"
        # The rollback branch runs in a fresh process; the tokens travel in the
        # environment, the wall flag on the command line so it is lowered after.
        exec "$0" --rollback "$OLD_SHA" $($MAINTENANCE && echo --maintenance)
    fi
fi

if $MAINTENANCE; then
    log "Lower the maintenance wall"
    maintenance lower
fi

# COMPOSE_FILE is exported above for the backend project; it names files that
# do not exist in the web checkout, so every web invocation runs without it.
web_compose() { env -u COMPOSE_FILE docker compose --project-directory "$WEB_CHECKOUT" "$@"; }
if [[ -f "$WEB_CHECKOUT/docker-compose.yml" ]]; then
    if $WEB; then
        log "Web frontend: pull, build, recreate ($WEB_CHECKOUT)"
        run git -C "$WEB_CHECKOUT" pull --ff-only origin master
        run git -C "$WEB_CHECKOUT" submodule update --init --recursive
        # The web Dockerfile stamps BUILD_ID into the entry files as a cache-buster.
        BUILD_ID="$(git -C "$WEB_CHECKOUT" rev-parse --short HEAD)" run web_compose build
        run web_compose up -d
    else
        log "Restart the frontend nginx so its pc2e upstream re-resolves to the new replica IPs"
        run web_compose restart app
    fi
else
    warn "frontend checkout not found at $WEB_CHECKOUT — restart its nginx by hand: docker compose restart app (set WEB_CHECKOUT in .env)"
fi

$DRY_RUN || verify_release

# After the release is verified, never before: the cleanup removes old
# rollback tags, and a deploy that failed must still find the one it needs.
log "Clean up what deploys leave behind (build cache, old rollback tags)"
run "$CHECKOUT/scripts/docker-cleanup.sh" "$IMAGE_APP" "$IMAGE_ENGINE"

log "Deployed $NEW_SHA (was $OLD_SHA). Rollback: $0 --rollback $OLD_SHA"
