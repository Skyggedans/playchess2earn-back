#!/usr/bin/env bash
#
# Installs the protected `stand` GitLab runner on pc2e-stand (EG-706): the
# shell executor that runs the deploy-stand jobs of the back and front
# pipelines. Run once, from the back checkout:  sudo bash deploy/gcp-stand/runner.sh glrt-...
#
# The token comes from GitLab: playchess2earn group → Build → Runners → New
# group runner, tag `stand`, "Run untagged jobs" off, Protected on.
set -euo pipefail

TOKEN="${1:?usage: sudo bash $0 <glrt-token>}"
KEY_FROM="$(getent passwd "${SUDO_USER:?run through sudo}" | cut -d: -f6)/.ssh"

log() { printf '\n\033[1;34m==> %s\033[0m\n' "$*"; }
die() { printf '\033[1;31mABORT:\033[0m %s\n' "$*" >&2; exit 1; }

[[ $EUID -eq 0 ]] || die "run with sudo"
[[ $TOKEN == glrt-* ]] || die "the token should start with glrt-"
[[ -d /opt/pc2e/playchess2earn-back/.git ]] || die "/opt/pc2e/playchess2earn-back is missing"
[[ -f $KEY_FROM/gitlab_deploy ]] || die "$KEY_FROM/gitlab_deploy is missing"

log "Install gitlab-runner"
if ! command -v gitlab-runner >/dev/null; then
    curl -fsSL https://packages.gitlab.com/install/repositories/runner/gitlab-runner/script.deb.sh | bash
    apt-get install -y gitlab-runner
fi
gitlab-runner --version | head -1

log "gitlab-runner may drive docker and write /opt/pc2e"
usermod -aG docker,pc2e gitlab-runner
home=$(getent passwd gitlab-runner | cut -d: -f6)
# Ubuntu's skeleton .bash_logout clears the console, which the shell executor
# reads as a failed job ("prepare environment: exit status 1").
rm -f "$home/.bash_logout"

log "GitLab deploy key for gitlab-runner"
install -d -o gitlab-runner -g gitlab-runner -m 700 "$home/.ssh"
install -o gitlab-runner -g gitlab-runner -m 600 "$KEY_FROM/gitlab_deploy" "$home/.ssh/gitlab_deploy"
printf 'Host gitlab.com\n  IdentityFile ~/.ssh/gitlab_deploy\n  IdentitiesOnly yes\n' > "$home/.ssh/config"
grep '^gitlab.com ' "$KEY_FROM/known_hosts" > "$home/.ssh/known_hosts"
chown gitlab-runner:gitlab-runner "$home/.ssh/config" "$home/.ssh/known_hosts"
chmod 600 "$home/.ssh/config"

log "Register the runner"
if grep -q 'name = "pc2e-stand"' /etc/gitlab-runner/config.toml 2>/dev/null; then
    echo "already registered"
else
    gitlab-runner register --non-interactive \
        --url https://gitlab.com \
        --token "$TOKEN" \
        --executor shell \
        --name pc2e-stand
fi
systemctl restart gitlab-runner
gitlab-runner verify 2>&1 | tail -2

log "Check what a deploy job will do, as gitlab-runner"
sudo -u gitlab-runner -H ssh -T git@gitlab.com 2>&1 | head -1 || true
sudo -u gitlab-runner -H git -C /opt/pc2e/playchess2earn-back fetch -q origin && echo "back fetch ok"
sudo -u gitlab-runner -H git -C /opt/pc2e/playchess2earn-front fetch -q origin && echo "front fetch ok"
sudo -u gitlab-runner -H docker ps --format '{{.Names}}' | grep -c playchess2earn-back | sed 's/^/back containers visible: /'

log "Done. In GitLab the runner pc2e-stand should now show as online."
