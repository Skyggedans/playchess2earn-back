#!/usr/bin/env bash
#
# The production topology on one machine: two pc2e replicas behind Traefik,
# the STOMP relay through Artemis (primary + backup under ZooKeeper, behind the
# nginx TCP balancer), one Postgres, one Redis — prod's own compose files
# (docker-compose.yml + docker-compose.prod.yml) with docker-compose.e2e-cluster.yml
# on top for isolation, as a compose project of its own. Neither CI nor
# scripts/e2e-stack.sh runs more than one JVM; this is what does.
#
# Usage:
#   scripts/e2e-cluster.sh build [<ref>]  # image pc2e-cluster:<sha> from a clean clone of <ref>
#                                          # (default origin/main); prints the tag
#   scripts/e2e-cluster.sh up              # start (or re-render and update) the stack, wait for
#                                          # both replicas and the route through Traefik
#   scripts/e2e-cluster.sh down            # remove the containers, volumes and state
#   scripts/e2e-cluster.sh status          # containers and their health
#   scripts/e2e-cluster.sh env             # `export` lines: network, URLs, PSQL, accounts
#   scripts/e2e-cluster.sh k6 <script.js> [-e NAME=value ...]
#                                          # k6 inside the project network (by container name)
#   scripts/e2e-cluster.sh psql            # psql on the stack's database (SQL on stdin)
#   scripts/e2e-cluster.sh players <n> [<prefix>] [<amount>]
#                                          # n pairs of ordinary players, each funded with
#                                          # <amount> (default 100); prints `export PAIRS=…`
#                                          # for e2e/cluster.js
#   scripts/e2e-cluster.sh audit <k6-log>  # per game named in the log (CLUSTER_GAME=<id>):
#                                          # ledger rows by type, ratings, notifications,
#                                          # reputation — what "exactly once" is checked against
#   scripts/e2e-cluster.sh disrupt <action> # kill <1|2> (SIGKILL, then start it again) |
#                                          # roll (restart replica 1, then 2, each to healthy) |
#                                          # failover [<s>] (stop the Artemis primary, start it
#                                          # again after <s> seconds, default 25) |
#                                          # wall [<s>] (raise the maintenance wall through
#                                          # replica 1 with ADMIN_TOKEN, lower it after <s>,
#                                          # default 60)
#   scripts/e2e-cluster.sh disrupt-on-mark <k6-log> <action>
#                                          # waits for e2e/cluster.js's CLUSTER_MARK=disrupt line,
#                                          # then runs `disrupt <action>` (start it in the background);
#                                          # action `claim [<s>]`: for every game a late-move mark
#                                          # names, holds the timer sweep's claim (timer_check_lock)
#                                          # for <s> seconds (default 15), as a replica that died
#                                          # holding it would, until k6 has finished;
#                                          # action `stale-clock`: for every game a stale-clock
#                                          # mark names, reads the clock payload before white's
#                                          # move, puts the same bytes back after it and indexes
#                                          # the game due at once, as a replica that died between
#                                          # the commit and Redis leaves it (EG-518); at the check
#                                          # mark, logs the index entry beside the saved game's clock;
#                                          # action `stale-board`: for every game a stale-board mark
#                                          # names, keeps the board cache's bytes after 1...e5 and
#                                          # puts them back once more plies are played, as a lost
#                                          # cache write after a commit leaves it (EG-542); at the
#                                          # check mark, logs the cache beside the saved game's record
#   scripts/e2e-cluster.sh broker-acl      # what the active Artemis broker itself lets each login
#                                          # do (EG-534): raw STOMP from inside its container, then
#                                          # the logins of the sessions it holds; run it while a
#                                          # scenario holds sockets open (e.g. CLUSTER_SCENARIO=idle)
#   scripts/e2e-cluster.sh compose <args>  # docker compose with this project's files and env
#
# Reaching it:
#   - inside the network (k6 via the `k6` command): the replicas as
#     http://<project>-pc2e-1:8080 and http://<project>-pc2e-2:8080, Traefik as
#     http://<API domain> (an alias of the Traefik container, so the Host matches);
#   - from the host: Traefik on 127.0.0.1:<port> with `Host: <API domain>`; or
#     http://<API domain> itself with curl under the CURL_HOME that `env` exports
#     (its .curlrc maps the domain to that port), which is how
#     scripts/e2e-accounts.sh and the other curl-based scripts reach it unchanged:
#       eval "$(scripts/e2e-cluster.sh env)"
#       eval "$(HTTP_URL=$TRAEFIK_URL scripts/e2e-accounts.sh)"
#       scripts/e2e-fund.sh "$E2E_WHITE_NICKNAME=20" "$E2E_BLACK_NICKNAME=100"
# The sticky cookie is Secure, so over plain HTTP neither k6 nor a browser
# sends it back: every request through Traefik is balanced on its own — one
# player's REST calls and socket land on either replica. That is the worst case,
# and the default here.
#
# Environment (all optional; `up` renders them into the stack's env file, so
# changing one is another `up`, which recreates what changed):
#   E2E_CLUSTER_PROJECT       compose project, default pc2e-cluster
#   E2E_CLUSTER_STATE_DIR     env file, secrets, build clone and logs,
#                             default ${XDG_STATE_HOME:-~/.local/state}/<project>
#   E2E_CLUSTER_IMAGE         the pc2e image, default the newest pc2e-cluster:* tag
#   E2E_CLUSTER_HTTP_PORT     Traefik on the host (loopback), default 18180
#   E2E_CLUSTER_API_DOMAIN    the router's Host, default api.cluster.test
#   PC2E_MEMORY_LIMIT         per replica, default 1536m (prod 2g)
#   E2E_MONEY_ENFORCE         MONEY_ENFORCE, default true (staked scenarios)
#   E2E_FIRST_MOVE_TIMEOUT    GAME_FIRST_MOVE_TIMEOUT, default PT30S
#   E2E_DISCONNECT_GRACE      GAME_DISCONNECT_GRACE, default: application.yml's
#   E2E_SERVICE_ACCOUNTS      SERVICE_ACCOUNTS, default two svc-*@cluster.invalid accounts
#   E2E_CLUSTER_EXTRA_ENV     a file of NAME=value lines appended to the env file
#                             (only names the compose files pass to pc2e reach it)
#   E2E_READY_TIMEOUT         seconds to wait for both replicas, default 300
set -euo pipefail

CHECKOUT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
PROJECT="${E2E_CLUSTER_PROJECT:-pc2e-cluster}"
STATE_DIR="$(realpath -m -- "${E2E_CLUSTER_STATE_DIR:-${XDG_STATE_HOME:-$HOME/.local/state}/$PROJECT}")"
HTTP_PORT="${E2E_CLUSTER_HTTP_PORT:-18180}"
API_DOMAIN="${E2E_CLUSTER_API_DOMAIN:-api.cluster.test}"
READY_TIMEOUT="${E2E_READY_TIMEOUT:-300}"
K6_IMAGE=grafana/k6:1.8.1
ENV_FILE="$STATE_DIR/cluster.env"
NETWORK="${PROJECT}_default"

[[ "$PROJECT" =~ ^[a-z0-9][a-z0-9_-]*$ ]] || { echo "[e2e-cluster] error: bad project name $PROJECT" >&2; exit 1; }
# `down` removes the project's volumes: never let it be the dev stack's.
[[ "$PROJECT" != playchess2earn* ]] || { echo "[e2e-cluster] error: $PROJECT is the dev stack's project" >&2; exit 1; }
[[ "$STATE_DIR" != / && "$STATE_DIR" != "$HOME" ]] || { echo "[e2e-cluster] error: bad state dir $STATE_DIR" >&2; exit 1; }

log() { printf '[e2e-cluster %s] %s\n' "$(date +%H:%M:%S)" "$*" >&2; }
die() { log "error: $*"; exit 1; }

compose() {
    # env -u: a COMPOSE_FILE/COMPOSE_PROFILES in the caller's shell (the prod
    # host has both) must not add files or wake the profiled-off services.
    env -u COMPOSE_FILE -u COMPOSE_PROFILES -u COMPOSE_PROJECT_NAME \
        docker compose -p "$PROJECT" --project-directory "$CHECKOUT" --env-file "$ENV_FILE" \
        -f "$CHECKOUT/docker-compose.yml" \
        -f "$CHECKOUT/docker-compose.prod.yml" \
        -f "$CHECKOUT/docker-compose.e2e-cluster.yml" "$@"
}

replica() { printf '%s-pc2e-%s' "$PROJECT" "$1"; }

newest_image() {
    docker image ls --format '{{.CreatedAt}}\t{{.Repository}}:{{.Tag}}' pc2e-cluster 2> /dev/null \
        | sort -r | head -n 1 | cut -f2
}

# --- build -------------------------------------------------------------------

# The Dockerfile COPYs .git as a directory (a worktree's .git is a file), and
# the scalachess wrapper is on no remote: so a plain clone of the ref, with
# the wrapper and its module repository copied in from this checkout.
cmd_build() {
    local ref="${1:-origin/main}" sha src log_file
    sha="$(git -C "$CHECKOUT" rev-parse --short "$ref^{commit}")" || die "no such ref: $ref"
    src="$STATE_DIR/src"
    log_file="$STATE_DIR/build-$sha.log"
    [[ -d "$CHECKOUT/scalachess-wrapper/src" ]] || die "no scalachess-wrapper in $CHECKOUT (git submodule update --init)"
    [[ -d "$CHECKOUT/.git/modules/scalachess-wrapper" ]] || die "no .git/modules/scalachess-wrapper in $CHECKOUT"
    mkdir -p "$STATE_DIR"
    rm -rf "$src"
    log "cloning $ref ($sha) into $src"
    git clone -q --no-checkout "$CHECKOUT" "$src"
    git -C "$src" checkout -q "$sha"
    mkdir -p "$src/.git/modules"
    cp -a "$CHECKOUT/.git/modules/scalachess-wrapper" "$src/.git/modules/"
    git -C "$src/.git/modules/scalachess-wrapper" config core.worktree ../../../scalachess-wrapper
    rm -rf "$src/scalachess-wrapper"
    rsync -a --exclude target --exclude .bsp "$CHECKOUT/scalachess-wrapper/" "$src/scalachess-wrapper/"
    log "building pc2e-cluster:$sha (log: $log_file)"
    # No pipe: a failed build must fail here, not report the tail's success.
    if ! docker build --progress=plain -t "pc2e-cluster:$sha" "$src" > "$log_file" 2>&1; then
        grep -E 'error|FAILED|What went wrong' "$log_file" | tail -n 40 >&2 || true
        die "image build failed (log: $log_file)"
    fi
    log "built pc2e-cluster:$sha"
    echo "pc2e-cluster:$sha"
}

# --- up ----------------------------------------------------------------------

generate_secrets() {
    (
        umask 077
        [[ -s "$STATE_DIR/jwt.key" ]] || openssl rand -hex 32 > "$STATE_DIR/jwt.key"
        [[ -s "$STATE_DIR/pg.password" ]] || openssl rand -hex 16 > "$STATE_DIR/pg.password"
        [[ -s "$STATE_DIR/stomp-client.password" ]] || openssl rand -hex 16 > "$STATE_DIR/stomp-client.password"
        if [[ ! -s "$STATE_DIR/gcp.json" ]]; then
            openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$STATE_DIR/gcp-key.pem" 2> /dev/null
            jq -n --arg key "$(cat "$STATE_DIR/gcp-key.pem")" '{
                type: "service_account", project_id: "pc2e-e2e",
                private_key_id: "e2e0000000000000000000000000000000000000",
                private_key: $key, client_email: "e2e@pc2e-e2e.iam.gserviceaccount.com",
                client_id: "000000000000000000000", token_uri: "https://oauth2.googleapis.com/token"
            }' > "$STATE_DIR/gcp.json"
        fi
    )
    # Read by the JVM inside the container (another uid).
    chmod 644 "$STATE_DIR/gcp.json"
}

render_env() {
    local image="$1"
    {
        echo "# rendered by scripts/e2e-cluster.sh up; edits are overwritten"
        echo "E2E_CLUSTER_PROJECT=$PROJECT"
        echo "PC2E_IMAGE=$image"
        echo "E2E_CLUSTER_GCP_JSON=$STATE_DIR/gcp.json"
        echo "API_DOMAIN=$API_DOMAIN"
        echo "TRAEFIK_HTTP_PORT=127.0.0.1:$HTTP_PORT"
        echo "PC2E_MEMORY_LIMIT=${PC2E_MEMORY_LIMIT:-1536m}"
        echo "POSTGRES_USER=postgres"
        echo "POSTGRES_PASSWORD=$(cat "$STATE_DIR/pg.password")"
        echo "JWT_SECRET_KEY=$(cat "$STATE_DIR/jwt.key")"
        # The relay's client login (EG-534); the system login stays prod's default.
        echo "STOMP_RELAY_CLIENT_PASS=$(cat "$STATE_DIR/stomp-client.password")"
        # MinIO is profiled off here; prod's overlay still demands a root pair
        # to interpolate (EG-885). Nothing ever starts with it.
        echo "MINIO_ROOT_USER=e2e-cluster-unused"
        echo "MINIO_ROOT_PASSWORD=e2e-cluster-unused"
        echo "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_ID=e2e-client-id.apps.googleusercontent.com"
        echo "SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_SECRET=e2e"
        echo "LIVEKIT_URL=http://127.0.0.1:7880"
        echo "LIVEKIT_KEY=e2e"
        echo "LIVEKIT_SECRET=e2e"
        echo "ANALYSIS_ENABLED=false"
        echo "GEO_ENABLED=false"
        echo "GORUSH_URL="
        echo "SPRING_MAIL_HOST="
        echo "URLS_SERVER=http://$API_DOMAIN"
        echo "CORS_SUBDOMAINS=http://$API_DOMAIN,http://localhost:18090"
        echo "MANAGEMENT_ENDPOINTS=health,info,prometheus"
        echo "LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY=INFO"
        echo "LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_SECURITY_OAUTH2=INFO"
        echo "MONEY_ENFORCE=${E2E_MONEY_ENFORCE:-true}"
        echo "GAME_FIRST_MOVE_TIMEOUT=${E2E_FIRST_MOVE_TIMEOUT:-PT30S}"
        [[ -n "${E2E_DISCONNECT_GRACE:-}" ]] && echo "GAME_DISCONNECT_GRACE=$E2E_DISCONNECT_GRACE"
        echo "SERVICE_ACCOUNTS=${E2E_SERVICE_ACCOUNTS:-svc-white@cluster.invalid:cl-white-5b1e9c2a,svc-black@cluster.invalid:cl-black-7c3d0f81}"
        if [[ -n "${E2E_CLUSTER_EXTRA_ENV:-}" ]]; then
            [[ -f "$E2E_CLUSTER_EXTRA_ENV" ]] || die "E2E_CLUSTER_EXTRA_ENV=$E2E_CLUSTER_EXTRA_ENV does not exist"
            cat "$E2E_CLUSTER_EXTRA_ENV"
        fi
    } > "$ENV_FILE.tmp"
    chmod 600 "$ENV_FILE.tmp"
    mv "$ENV_FILE.tmp" "$ENV_FILE"
    # curl reads $CURL_HOME/.curlrc: the API domain, from the host, is Traefik.
    mkdir -p "$STATE_DIR/curl"
    printf 'connect-to = %s:80:127.0.0.1:%s\n' "$API_DOMAIN" "$HTTP_PORT" > "$STATE_DIR/curl/.curlrc"
}

health() { docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$1" 2> /dev/null || echo absent; }

through_traefik() {
    curl -fsS -m 3 -o /dev/null -w '%{http_code}' -H "Host: $API_DOMAIN" "http://127.0.0.1:$HTTP_PORT/" 2> /dev/null || true
}

wait_for_cluster() {
    local started n
    started="$(date +%s)"
    for ((n = 0; n < READY_TIMEOUT; n += 2)); do
        if [[ "$(health "$(replica 1)")" == healthy && "$(health "$(replica 2)")" == healthy \
            && "$(through_traefik)" == 200 ]]; then
            log "both replicas healthy and routed after $(($(date +%s) - started))s"
            return
        fi
        for i in 1 2; do
            [[ "$(health "$(replica "$i")")" =~ ^(exited|dead|absent)$ ]] && {
                docker logs --tail 150 "$(replica "$i")" >&2 || true
                die "$(replica "$i") is $(health "$(replica "$i")")"
            }
        done
        sleep 2
    done
    for i in 1 2; do docker logs --tail 80 "$(replica "$i")" >&2 || true; done
    die "not ready after ${READY_TIMEOUT}s: $(replica 1) $(health "$(replica 1)"), $(replica 2) $(health "$(replica 2)"), Traefik $(through_traefik)"
}

cmd_up() {
    local image="${E2E_CLUSTER_IMAGE:-$(newest_image)}"
    [[ -n "$image" ]] || die "no pc2e-cluster image; run: scripts/e2e-cluster.sh build"
    docker image inspect "$image" > /dev/null 2>&1 || die "no image $image"
    mkdir -p "$STATE_DIR"
    generate_secrets
    render_env "$image"
    log "starting $PROJECT with $image (Traefik on 127.0.0.1:$HTTP_PORT, Host $API_DOMAIN)"
    compose up -d --no-build --remove-orphans >&2
    wait_for_cluster
    cmd_status
}

cmd_down() {
    if [[ -f "$ENV_FILE" ]]; then
        log "removing $PROJECT (containers, network, volumes)"
        compose down -v --remove-orphans --timeout 45 >&2
    else
        # No env file: remove by project label, never by name pattern.
        local ids
        ids="$(docker ps -aq --filter "label=com.docker.compose.project=$PROJECT")"
        [[ -z "$ids" ]] || docker rm -f -v $ids > /dev/null
        docker volume ls -q --filter "label=com.docker.compose.project=$PROJECT" | xargs -r docker volume rm > /dev/null
        docker network rm "$NETWORK" > /dev/null 2>&1 || true
    fi
    rm -f "$ENV_FILE"
    log "down (secrets and build logs stay in $STATE_DIR)"
}

cmd_status() {
    docker ps -a --filter "label=com.docker.compose.project=$PROJECT" \
        --format '{{.Names}}\t{{.Status}}' | sort
    echo "traefik route: HTTP $(through_traefik) (Host $API_DOMAIN on 127.0.0.1:$HTTP_PORT)"
}

cmd_env() {
    [[ -f "$ENV_FILE" ]] || die "the stack is not up"
    local accounts
    accounts="$(grep '^SERVICE_ACCOUNTS=' "$ENV_FILE" | cut -d= -f2-)"
    printf 'export E2E_CLUSTER_NETWORK=%q\n' "$NETWORK"
    printf 'export REPLICA_1_URL=%q\n' "http://$(replica 1):8080"
    printf 'export REPLICA_2_URL=%q\n' "http://$(replica 2):8080"
    printf 'export TRAEFIK_URL=%q\n' "http://$API_DOMAIN"
    printf 'export TRAEFIK_HOST_URL=%q\n' "http://127.0.0.1:$HTTP_PORT"
    printf 'export API_DOMAIN=%q\n' "$API_DOMAIN"
    printf 'export PSQL=%q\n' "docker exec -i $PROJECT-postgres-1 psql -U postgres -d chess -tA"
    printf 'export CURL_HOME=%q\n' "$STATE_DIR/curl"
    printf 'export SERVICE_ACCOUNTS=%q\n' "$accounts"
}

cmd_k6() {
    local script="${1:-}"
    [[ -f "$script" ]] || die "usage: scripts/e2e-cluster.sh k6 <script.js> [-e NAME=value ...]"
    shift
    docker network inspect "$NETWORK" > /dev/null 2>&1 || die "no network $NETWORK; is the stack up?"
    docker run --rm -i --network "$NETWORK" "$@" "$K6_IMAGE" run --quiet - < "$script"
}

cmd_players() {
    local n="${1:-}" prefix="${2:-p}" amount="${3:-100}" pairs="" i
    [[ "$n" =~ ^[1-9][0-9]*$ ]] || die "usage: scripts/e2e-cluster.sh players <n> [<prefix>] [<amount>]"
    [[ "$prefix" =~ ^[a-z][a-z0-9]*$ ]] || die "a prefix is lower-case letters and digits: $prefix"
    eval "$(cmd_env)"
    for ((i = 1; i <= n; i++)); do
        eval "$(env -u GITHUB_ENV HTTP_URL="$TRAEFIK_URL" \
            E2E_WHITE_EMAIL="$prefix$i-white@cluster.invalid" E2E_WHITE_NICKNAME="${prefix}${i}White" \
            E2E_BLACK_EMAIL="$prefix$i-black@cluster.invalid" E2E_BLACK_NICKNAME="${prefix}${i}Black" \
            "$CHECKOUT/scripts/e2e-accounts.sh")"
        E2E_FUND_MAX_USERS=10000 "$CHECKOUT/scripts/e2e-fund.sh" \
            "$E2E_WHITE_NICKNAME=$amount" "$E2E_BLACK_NICKNAME=$amount" >&2
        pairs+="${pairs:+;}$E2E_WHITE,$E2E_BLACK"
    done
    printf 'export PAIRS=%q\n' "$pairs"
}

cmd_audit() {
    local log="${1:-}" ids
    [[ -f "$log" ]] || die "usage: scripts/e2e-cluster.sh audit <k6-log>"
    ids="$(grep -oE 'CLUSTER_GAME=[A-Za-z0-9_-]+' "$log" | cut -d= -f2 | sort -u | sed "s/.*/'&'/" | paste -sd,)"
    [[ -n "$ids" ]] || die "no CLUSTER_GAME=<id> lines in $log"
    docker exec -i "$PROJECT-postgres-1" psql -U postgres -d chess -P pager=off <<SQL
SELECT g.id, g.status, g.current_round_number AS rn,
  (SELECT string_agg(t || '×' || c, ' ' ORDER BY t) FROM (SELECT type t, count(*) c FROM balance_transactions WHERE reference_id = g.id GROUP BY type) x) AS ledger,
  (SELECT count(*) FROM rating_history WHERE game_id = g.id) AS ratings,
  (SELECT string_agg(t || '×' || c, ' ' ORDER BY t) FROM (SELECT type t, count(*) c FROM notifications WHERE lobby_game_id = g.id OR target_id = g.id GROUP BY type) x) AS notifications,
  (SELECT string_agg(reason || delta || '×' || c, ' ') FROM (SELECT reason, delta, count(*) c FROM reputation_events WHERE game_id = g.id GROUP BY 1, 2) x) AS reputation
FROM games g WHERE g.id IN ($ids) ORDER BY g.id;
SQL
}

wait_healthy() {
    local c="$1" i
    for ((i = 0; i < 180; i++)); do
        [[ "$(health "$c")" == healthy ]] && return
        sleep 1
    done
    die "$c not healthy after 180 s"
}

cmd_disrupt() {
    local action="${1:-}"
    case "$action" in
        kill)
            local r="${2:-}" c
            [[ "$r" == 1 || "$r" == 2 ]] || die "usage: disrupt kill <1|2>"
            c="$(replica "$r")"
            # A crash, not a stop: no graceful shutdown, no DISCONNECT for its
            # sessions. `docker kill` counts as a manual stop, so restart: always
            # does not bring it back — start it by hand, as an orchestrator would.
            log "SIGKILL $c"
            docker kill "$c" > /dev/null
            sleep 5
            docker start "$c" > /dev/null
            wait_healthy "$c"
            log "$c is back"
            ;;
        roll)
            # A deploy: one replica at a time, each back to healthy before the next.
            for r in 1 2; do
                log "restarting $(replica "$r")"
                docker restart -t 45 "$(replica "$r")" > /dev/null
                wait_healthy "$(replica "$r")"
            done
            log "both replicas restarted"
            ;;
        failover)
            local back="${2:-25}"
            log "stopping the Artemis primary"
            docker stop -t 2 "$PROJECT-artemis-primary-1" > /dev/null
            sleep "$back"
            log "starting the Artemis primary again"
            docker start "$PROJECT-artemis-primary-1" > /dev/null
            ;;
        wall)
            local up="${2:-60}" r
            [[ -n "${ADMIN_TOKEN:-}" ]] || die "disrupt wall needs ADMIN_TOKEN (an ADMIN's JWT)"
            # The admin API through a replica, from inside the network; curl's
            # container is the cheapest client there.
            log "raising the maintenance wall"
            r="$(docker run --rm --network "$NETWORK" curlimages/curl:8.11.1 -s -o /dev/null -w '%{http_code}' \
                -X POST -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Content-Type: application/json' \
                --data '{"note":"e2e-cluster wall"}' "http://$(replica 1):8080/admin/maintenance")"
            log "wall up (HTTP $r); lowering it in ${up}s"
            sleep "$up"
            r="$(docker run --rm --network "$NETWORK" curlimages/curl:8.11.1 -s -o /dev/null -w '%{http_code}' \
                -X DELETE -H "Authorization: Bearer $ADMIN_TOKEN" "http://$(replica 1):8080/admin/maintenance")"
            log "wall down (HTTP $r)"
            ;;
        *) die "usage: disrupt kill <1|2> | roll | failover [<s>] | wall [<s>]" ;;
    esac
}

cmd_disrupt_on_mark() {
    local log="${1:-}"
    [[ -n "$log" ]] || die "usage: disrupt-on-mark <k6-log> <action>"
    shift
    local i
    for ((i = 0; i < 3000; i++)); do
        grep -q 'CLUSTER_MARK=disrupt' "$log" 2> /dev/null && break
        sleep 0.2
    done
    grep -q 'CLUSTER_MARK=disrupt' "$log" 2> /dev/null || die "no CLUSTER_MARK=disrupt in $log after 600 s"
    if [[ "${1:-}" == claim ]]; then
        claim_on_marks "$log" "${2:-15}"
    elif [[ "${1:-}" == stale-clock ]]; then
        stale_clock_on_marks "$log"
    elif [[ "${1:-}" == stale-board ]]; then
        stale_board_on_marks "$log"
    else
        cmd_disrupt "$@"
    fi
}

# Holds the timer sweep's claim on every game a late-move mark names, as a
# replica that died holding it would (EG-516): while it stands no sweep looks
# at the game, so only a move can find the flag. Each mark is claimed once,
# within a poll of it being printed — long before the flag falls. Runs until
# k6 prints its summary, or 600 s.
claim_on_marks() {
    local log="$1" ttl="$2" seen=" " batch id i
    for ((i = 0; i < 3000; i++)); do
        batch=""
        for id in $(grep -o 'CLUSTER_MARK=disrupt late-move game=[A-Za-z0-9_-]*' "$log" 2> /dev/null | sed 's/.*game=//'); do
            [[ "$seen" == *" $id "* ]] && continue
            seen+="$id "
            batch+="SET timer_check_lock::$id 1 EX $ttl"$'\n'
        done
        if [[ -n "$batch" ]]; then
            printf '%s' "$batch" | docker exec -i "$PROJECT-redis-1" redis-cli > /dev/null
            log "holding the timer sweep's claim for ${ttl}s on $(grep -c . <<< "$batch") game(s)"
        fi
        grep -qE 'checks_total|checks\.{3}|iteration_duration' "$log" 2> /dev/null && return 0
        sleep 0.2
    done
}

# Leaves each stale-clock game as a replica that died between white's commit
# and Redis would (EG-518): at the `snap` mark it reads the clock payload
# black's reply wrote; at `restore`, after white's move, it puts those bytes
# back and indexes the game due now -- a member as the template writes it,
# JSON-quoted. At `check` it logs the index entry and the payload beside the
# saved game's clock (the last ply's time plus the side on move's time).
# Runs until k6 prints its summary, or 600 s.
stale_clock_on_marks() {
    local log="$1" handled=" " mark step id key i payload now
    for ((i = 0; i < 3000; i++)); do
        while read -r mark; do
            [[ -n "$mark" ]] || continue
            step="${mark#CLUSTER_MARK=disrupt stale-clock }"
            step="${step%% *}"
            id="${mark##*game=}"
            key="$step:$id"
            [[ "$handled" == *" $key "* ]] && continue
            handled+="$key "
            case "$step" in
                snap)
                    docker exec "$PROJECT-redis-1" redis-cli --raw GET "timers_cache::$id" > "$STATE_DIR/stale-clock-$id.payload"
                    log "stale-clock $id: read the payload $(cat "$STATE_DIR/stale-clock-$id.payload")"
                    ;;
                restore)
                    payload="$(cat "$STATE_DIR/stale-clock-$id.payload")"
                    now="$(date +%s%3N)"
                    docker exec "$PROJECT-redis-1" redis-cli SET "timers_cache::$id" "$payload" EX 86400 > /dev/null
                    docker exec "$PROJECT-redis-1" redis-cli ZADD game_timer_deadlines "$now" "\"$id\"" > /dev/null
                    log "stale-clock $id: put the payload back and indexed it due at $now"
                    ;;
                check)
                    log "stale-clock $id: index $(docker exec "$PROJECT-redis-1" redis-cli ZSCORE game_timer_deadlines "\"$id\"")," \
                        "payload $(docker exec "$PROJECT-redis-1" redis-cli --raw GET "timers_cache::$id")," \
                        "saved game $(cmd_psql -c "select g.current_side || ' ' || ((select max(m.time) from moves m where m.game_id = g.id and m.round_number = g.current_round_number) + case g.current_side when 'WHITE' then g.white_player_time else g.black_player_time end) from games g where g.id = '$id'")"
                    ;;
            esac
        done < <(grep -o 'CLUSTER_MARK=disrupt stale-clock [a-z]* game=[A-Za-z0-9_-]*' "$log" 2> /dev/null)
        grep -qE 'checks_total|checks\.{3}|iteration_duration' "$log" 2> /dev/null && return 0
        sleep 0.2
    done
}

# Leaves each stale-board game's board cache as a cache write lost after a
# commit leaves it (EG-542): at the `snap` mark it keeps the entry's bytes as
# black's 1...e5 wrote them; at `restore`, once more plies are played, it puts
# those bytes back with the TTL the key had. At `check` it logs the cache
# beside the saved game's ply count, SAN record and move rows. Runs until k6
# prints its summary, or 600 s.
stale_board_on_marks() {
    local log="$1" handled=" " mark step id key i ttl
    for ((i = 0; i < 3000; i++)); do
        while read -r mark; do
            [[ -n "$mark" ]] || continue
            step="${mark#CLUSTER_MARK=disrupt stale-board }"
            step="${step%% *}"
            id="${mark##*game=}"
            key="$step:$id"
            [[ "$handled" == *" $key "* ]] && continue
            handled+="$key "
            case "$step" in
                snap)
                    docker exec "$PROJECT-redis-1" redis-cli --raw GET "lichess_cache::$id" > "$STATE_DIR/stale-board-$id.entry"
                    log "stale-board $id: kept the board cache $(cat "$STATE_DIR/stale-board-$id.entry")"
                    ;;
                restore)
                    ttl="$(docker exec "$PROJECT-redis-1" redis-cli TTL "lichess_cache::$id")"
                    ((ttl > 0)) || ttl=86400
                    docker exec "$PROJECT-redis-1" redis-cli SET "lichess_cache::$id" "$(cat "$STATE_DIR/stale-board-$id.entry")" EX "$ttl" > /dev/null
                    log "stale-board $id: put it back for ${ttl}s: $(docker exec "$PROJECT-redis-1" redis-cli --raw GET "lichess_cache::$id")"
                    ;;
                check)
                    log "stale-board $id: cache $(docker exec "$PROJECT-redis-1" redis-cli --raw GET "lichess_cache::$id")," \
                        "saved game $(cmd_psql -c "select g.half_moves || ' | ' || coalesce(g.sans, '') || ' | ' || coalesce((select string_agg(m.san, ' ' order by m.number) from moves m where m.game_id = g.id and m.round_number = g.current_round_number), '') from games g where g.id = '$id'")"
                    ;;
            esac
        done < <(grep -o 'CLUSTER_MARK=disrupt stale-board [a-z]* game=[A-Za-z0-9_-]*' "$log" 2> /dev/null)
        grep -qE 'checks_total|checks\.{3}|iteration_duration' "$log" 2> /dev/null && return 0
        sleep 0.2
    done
}

cmd_psql() {
    docker exec -i "$PROJECT-postgres-1" psql -U postgres -d chess -tA -v ON_ERROR_STOP=1 "$@"
}

# --- broker-acl --------------------------------------------------------------

# The broker that accepts on 61616 now: the backup keeps its acceptor closed
# until it is promoted.
active_broker() {
    local name id
    for name in artemis-primary artemis-backup; do
        id="$(compose ps -q "$name" 2> /dev/null)"
        [[ -n "$id" ]] && docker exec "$id" nc -z 127.0.0.1 61616 2> /dev/null && { echo "$name $id"; return; }
    done
    die "no Artemis broker accepts on 61616"
}

# One raw STOMP session on the broker container [1], logged in as [2]/[3];
# each further argument is a frame, `COMMAND|header:value|…|body`. Prints the
# command and the message/receipt headers of every frame the broker sent back
# within PROBE_READ_S (default 2) seconds of the last one.
stomp_probe() {
    local broker="$1" login="$2" passcode="$3"
    shift 3
    docker exec -i -e LOGIN="$login" -e PASSCODE="$passcode" -e READ_S="${PROBE_READ_S:-2}" "$broker" bash -s -- "$@" << 'PROBE'
# The broker closes the socket after an ERROR: a frame written after that
# must fail quietly, not kill the probe before it reads what was answered.
trap '' PIPE
exec 3<> /dev/tcp/127.0.0.1/61616
send() {
    local IFS='|' part head body=""
    read -ra part <<< "$1"
    head="${part[0]}"$'\n'
    for ((i = 1; i < ${#part[@]}; i++)); do
        if [[ "${part[$i]}" == *:* ]]; then head+="${part[$i]}"$'\n'; else body="${part[$i]}"; fi
    done
    printf '%s\n%s\0' "$head" "$body" >&3 2> /dev/null || true
}
send "CONNECT|accept-version:1.2|host:/|login:$LOGIN|passcode:$PASSCODE|heart-beat:0,0"
for f in "$@"; do send "$f"; sleep 0.3; done
timeout "$READ_S" cat <&3 | tr '\0' '\n' | grep -E '^(CONNECTED|RECEIPT|ERROR|MESSAGE)$|^(message|receipt-id|subscription):' || true
PROBE
}

# The logins of the broker's STOMP connections, one per line, from its
# management API (Jolokia, as the system login).
broker_logins() {
    local name="$1" broker="$2" login="$3" passcode="$4" request
    request="$(jq -nc --arg mbean "org.apache.activemq.artemis:broker=\"$name\"" '{
        type: "exec", mbean: $mbean, operation: "listConnections(java.lang.String,int,int)",
        arguments: ["{\"field\":\"protocol\",\"operation\":\"EQUALS\",\"value\":\"STOMP\"}", 1, 10000]
    }')"
    docker exec "$broker" wget -q -O - --header 'Content-Type: application/json' --header 'Origin: http://localhost' \
        --post-data "$request" "http://$login:$passcode@127.0.0.1:8161/console/jolokia/" \
        | jq -r '.value | fromjson | .data[] | .users'
}

cmd_broker_acl() {
    [[ -f "$ENV_FILE" ]] || die "the stack is not up"
    local name broker sys_user sys_pass client_user client_pass topic out logins fails=0
    read -r name broker <<< "$(active_broker)"
    # The logins as the replicas were given them.
    sys_user="$(docker exec "$(replica 1)" printenv STOMP_RELAY_USER)"
    sys_pass="$(docker exec "$(replica 1)" printenv STOMP_RELAY_PASS)"
    client_user="$(docker exec "$(replica 1)" printenv STOMP_RELAY_CLIENT_USER || true)"
    client_pass="$(docker exec "$(replica 1)" printenv STOMP_RELAY_CLIENT_PASS || true)"
    [[ -n "$client_user" ]] || die "the replicas have no STOMP_RELAY_CLIENT_USER"
    topic="/topic/e2e-broker-acl/$(openssl rand -hex 4)"
    log "broker $name; system login $sys_user, client login $client_user; probe topic $topic"
    pass() { log "ok: $*"; }
    flunk() { log "FAIL: $*"; fails=$((fails + 1)); }

    # Which login each STOMP session on the broker holds: one system session
    # per replica, every other one a client socket's, which must be the
    # client login. Read before the probes below add sessions of their own.
    if logins="$(broker_logins "$name" "$broker" "$sys_user" "$sys_pass")" && [[ -n "$logins" ]]; then
        log "STOMP sessions by login: $(sort <<< "$logins" | uniq -c | tr -s ' ' | tr '\n' ';')"
        local system clients
        system="$(grep -cx -- "$sys_user" <<< "$logins" || true)"
        clients="$(grep -cx -- "$client_user" <<< "$logins" || true)"
        if [[ "$system" -le 2 ]]; then pass "$system session(s) hold the system login, the relays' own"; else flunk "$system sessions hold the system login: client sockets log in as the system"; fi
        if [[ "$clients" -ge 1 ]]; then pass "$clients client socket session(s) hold the client login"; else flunk "no session holds the client login (no socket open? run during a scenario)"; fi
    else
        flunk "could not read the broker's sessions through Jolokia"
    fi

    # The system login publishes first, which also creates the probe topic's
    # address: the client's SEND below is then refused for the SEND alone.
    out="$(stomp_probe "$broker" "$sys_user" "$sys_pass" "SEND|destination:$topic|receipt:send|eg534-marker")"
    if grep -qx 'receipt-id:send' <<< "$out" && ! grep -qx ERROR <<< "$out"; then
        pass "the system login publishes"
    else
        flunk "the system login cannot publish: $(tr '\n' ' ' <<< "$out")"
    fi

    out="$(stomp_probe "$broker" "$client_user" "$client_pass" "SUBSCRIBE|id:1|destination:$topic|receipt:sub" "UNSUBSCRIBE|id:1|receipt:unsub")"
    if grep -qx 'receipt-id:sub' <<< "$out" && grep -qx 'receipt-id:unsub' <<< "$out" && ! grep -qx ERROR <<< "$out"; then
        pass "the client login subscribes and takes it back"
    else
        flunk "the client login cannot subscribe and unsubscribe: $(tr '\n' ' ' <<< "$out")"
    fi

    # Artemis names no permission in the ERROR (AMQ339011 Error sending
    # message), but the same login just created this address and subscribed
    # to it: what it lacks here is `send`.
    out="$(stomp_probe "$broker" "$client_user" "$client_pass" "SEND|destination:$topic|receipt:send|eg534-marker")"
    if grep -qx ERROR <<< "$out" && ! grep -qx RECEIPT <<< "$out"; then
        pass "the broker refuses the client login a SEND: $(grep '^message:' <<< "$out" | head -1 | cut -c1-60)"
    else
        flunk "the broker let the client login SEND: $(tr '\n' ' ' <<< "$out")"
    fi

    # A pattern subscription held while the system publishes: routing by
    # wildcard is off, so it hears nothing.
    PROBE_READ_S=5 stomp_probe "$broker" "$client_user" "$client_pass" "SUBSCRIBE|id:h|destination:/topic/#|receipt:subh" > "$STATE_DIR/broker-acl.hash" &
    sleep 1.5
    stomp_probe "$broker" "$sys_user" "$sys_pass" "SEND|destination:$topic|receipt:send2|eg534-marker" > /dev/null
    wait
    if ! grep -qx 'receipt-id:subh' "$STATE_DIR/broker-acl.hash"; then
        flunk "the /topic/# probe was not subscribed: $(tr '\n' ' ' < "$STATE_DIR/broker-acl.hash")"
    elif [[ "$(grep -cx 'subscription:h' "$STATE_DIR/broker-acl.hash" || true)" == 0 ]]; then
        pass "a /topic/# subscription hears nothing"
    else
        flunk "a /topic/# subscription heard $(grep -cx 'subscription:h' "$STATE_DIR/broker-acl.hash") frame(s)"
    fi

    [[ "$fails" == 0 ]] || die "broker-acl: $fails check(s) failed"
    log "broker-acl: all checks passed"
}

case "${1:-}" in
    build) shift; cmd_build "$@" ;;
    up) cmd_up ;;
    down) cmd_down ;;
    status) cmd_status ;;
    env) cmd_env ;;
    k6) shift; cmd_k6 "$@" ;;
    psql) shift; cmd_psql "$@" ;;
    players) shift; cmd_players "$@" ;;
    audit) shift; cmd_audit "$@" ;;
    disrupt) shift; cmd_disrupt "$@" ;;
    disrupt-on-mark) shift; cmd_disrupt_on_mark "$@" ;;
    broker-acl) cmd_broker_acl ;;
    compose) shift; [[ -f "$ENV_FILE" ]] || die "the stack is not up"; compose "$@" ;;
    -h | --help | help) sed -n '2,/^set -euo pipefail$/p' "${BASH_SOURCE[0]}" | sed '$d' | sed 's/^# \{0,1\}//' ;;
    *) echo "usage: $0 build [<ref>]|up|down|status|env|k6 <script>|psql|players <n>|audit <log>|disrupt <action>|disrupt-on-mark <log> <action>|broker-acl|compose <args>" >&2; exit 2 ;;
esac
