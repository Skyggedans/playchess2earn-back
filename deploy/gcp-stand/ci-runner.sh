#!/usr/bin/env bash
#
# Adds the two test runners to pc2e-stand (EG-729), beside the `stand` shell
# runner that deploys: docker executors tagged `pc2e` and `pc2e-host`, which
# is where every `ci-image`, `test` and `e2e` job of both pipelines runs. The
# stand is always on, so CI no longer waits for a developer's workstation.
#
# Run once, from the back checkout:  sudo bash deploy/gcp-stand/ci-runner.sh
#
# It asks for two tokens. They come from GitLab: playchess2earn group → Build →
# Runners → New group runner, twice:
#
#   tag `pc2e`,      Protected on, "Run untagged jobs" off
#   tag `pc2e-host`, Protected on, "Run untagged jobs" off
#
# The same tags must not be served by two machines at once: the CI images and
# /ci-cache/back-green live in one Docker daemon, and a pipeline whose jobs
# land on two of them fails. Pause the workstation's runners in GitLab before
# this, or pause these two to hand CI back.
set -euo pipefail

CONFIG=/etc/gitlab-runner/config.toml

log() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31mABORT:\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "run with sudo"
[[ -f $CONFIG ]] || die "$CONFIG is missing: deploy/gcp-stand/runner.sh installs the runner first"
command -v docker >/dev/null || die "docker is missing"

if grep -q 'name = "pc2e-ci"' "$CONFIG"; then
    die "the test runners are already in $CONFIG"
fi

# Read, not passed as arguments: an argument stays in the shell history.
read -rsp 'Token of the runner tagged pc2e: ' TOKEN_BRIDGE; echo
read -rsp 'Token of the runner tagged pc2e-host: ' TOKEN_HOST; echo

[[ $TOKEN_BRIDGE == glrt-* && $TOKEN_HOST == glrt-* ]] || die "both tokens should start with glrt-"
[[ $TOKEN_BRIDGE != "$TOKEN_HOST" ]] || die "the two runners have different tokens"

log "The cache every job mounts at /ci-cache"
docker volume create pc2e-ci-cache >/dev/null
docker volume inspect pc2e-ci-cache --format '{{.Mountpoint}}'

log "Ports the web E2E publishes on this host"
# scripts/e2e-stack.sh and tool/e2e_web.sh use these on 127.0.0.1.
for port in 18080 18090 15432 16379 18545; do
    if ss -ltn 2>/dev/null | grep -q ":$port "; then
        die "port $port is already in use on this host"
    fi
done
echo "18080 18090 15432 16379 18545 are free"

log "Add the runners to $CONFIG"
cp -a "$CONFIG" "$CONFIG.before-ci-runner"

# One job at a time, as on the workstation. With two, the front's suite and
# the back's ran side by side on the first day and a clock-reading front test
# missed its half second.
sed -i 's/^concurrent = .*/concurrent = 1/' "$CONFIG"

# Three runner entries share that one job slot, and with it one long-polling
# worker. Without a second request slot each, a job waits out the other
# entries' polls: the first retried job here sat pending for three minutes.
grep -q 'request_concurrency' "$CONFIG" ||
    sed -i '/^  executor = "shell"/a\  request_concurrency = 2' "$CONFIG"

cat >> "$CONFIG" <<TOML

# Tag \`pc2e\`: jobs on the default bridge network (EG-729). The settings are
# deploy/gitlab-runner/config.toml.example's.
[[runners]]
  name = "pc2e-ci"
  url = "https://gitlab.com"
  token = "$TOKEN_BRIDGE"
  executor = "docker"
  limit = 1
  request_concurrency = 2
  output_limit = 16384
  [runners.docker]
    image = "debian:trixie-slim"
    pull_policy = ["if-not-present"]
    allowed_pull_policies = ["always", "if-not-present"]
    volumes = ["/var/run/docker.sock:/var/run/docker.sock", "pc2e-ci-cache:/ci-cache", "/cache"]
    memory = "10g"
    memory_swap = "10g"
    shm_size = 2147483648

# Tag \`pc2e-host\`: jobs that start containers through the socket and reach
# them on localhost — the back's Testcontainers suite and the web E2E.
[[runners]]
  name = "pc2e-ci-host"
  url = "https://gitlab.com"
  token = "$TOKEN_HOST"
  executor = "docker"
  limit = 1
  request_concurrency = 2
  output_limit = 16384
  [runners.docker]
    image = "debian:trixie-slim"
    network_mode = "host"
    pull_policy = ["if-not-present"]
    allowed_pull_policies = ["always", "if-not-present"]
    volumes = ["/var/run/docker.sock:/var/run/docker.sock", "pc2e-ci-cache:/ci-cache", "/cache"]
    memory = "10g"
    memory_swap = "10g"
    shm_size = 2147483648
TOML

chmod 600 "$CONFIG"

log "Restart and verify"
systemctl restart gitlab-runner
gitlab-runner verify 2>&1 | tail -4

log "Done. All three runners should be green in the group's runner list within a minute."
echo "To undo: sudo cp -a $CONFIG.before-ci-runner $CONFIG && sudo systemctl restart gitlab-runner"
