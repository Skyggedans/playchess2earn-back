#!/usr/bin/env bash
#
# GCE startup script for the trial stand (scripts/gcp-stand.sh create passes it
# as metadata). It prepares the host and stops there: the two checkouts need the
# operator's GitLab credential, so cloning is a step in docs/gcp-stand.md, not here.
#
# It runs once, as root, on first boot. Watch it with:
#   cloud-init status --wait ; journalctl -u google-startup-scripts -f
set -euo pipefail

export DEBIAN_FRONTEND=noninteractive

apt-get update -y
apt-get install -y ca-certificates curl gnupg git jq zstd nginx certbot python3-certbot-nginx

# Docker from Docker's own repository, not Ubuntu's. The compose files use the
# `!reset` and `!override` merge tags, which need Compose v2.24 or newer; the
# distro package is older than that and fails to parse docker-compose.prod.yml.
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] \
https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
    > /etc/apt/sources.list.d/docker.list
apt-get update -y
apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin

systemctl enable --now docker

# The external network both compose projects attach to: the backend's Traefik
# and pc2e replicas on one side, the web frontend's nginx (which reaches the
# Spring `seo` module over it for SSI) on the other.
docker network inspect pc2e_edge >/dev/null 2>&1 || docker network create pc2e_edge

# Headroom for the image build. `./gradlew bootJar` plus the Kotlin daemon wants
# several GB on top of the running stack, and on a 32 GB box that is close; a
# swap file turns what would be an OOM kill of the daemon into a slow build.
# Low swappiness keeps the JVMs themselves out of it in steady state.
if [[ ! -f /swapfile ]]; then
    fallocate -l 4G /swapfile
    chmod 600 /swapfile
    mkswap /swapfile
    swapon /swapfile
    echo '/swapfile none swap sw 0 0' >> /etc/fstab
    echo 'vm.swappiness=10' > /etc/sysctl.d/99-pc2e-swappiness.conf
    sysctl -p /etc/sysctl.d/99-pc2e-swappiness.conf
fi

# nginx ships a default site on :80 that would answer for every host and get in
# certbot's way; the stand's own config replaces it (deploy/gcp-stand/nginx.conf).
rm -f /etc/nginx/sites-enabled/default

# Whoever logs in over `gcloud compute ssh` should be able to drive Docker. The
# login user is created by the guest agent after this script runs, so add the
# group membership for every human account that exists at that point as well as
# for the ones the agent will create (oslogin puts them in `google-sudoers`).
getent group docker >/dev/null || groupadd docker
for u in $(getent passwd | awk -F: '$3 >= 1000 && $3 < 65534 {print $1}'); do
    usermod -aG docker "$u" || true
done
cat > /etc/profile.d/99-pc2e-docker-group.sh <<'PROFILE'
# The guest agent creates SSH logins lazily, after the startup script has run,
# so a fresh account can miss the docker group. Join it on first login instead.
if ! id -nG "$USER" 2>/dev/null | tr ' ' '\n' | grep -qx docker; then
    sudo usermod -aG docker "$USER" 2>/dev/null || true
    echo "added $USER to the docker group — log out and back in for it to take effect"
fi
PROFILE

echo "pc2e stand: host ready"
