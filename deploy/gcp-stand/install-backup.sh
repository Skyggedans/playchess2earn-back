#!/usr/bin/env bash
#
# Installs the nightly database backup on the stand (EG-699). Run once, from
# the back checkout:  sudo deploy/gcp-stand/install-backup.sh
#
# Takes the first backup at once, so the age check has something to read.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

install -d -o root -g pc2e -m 2775 /var/backups/pc2e
install -m 0644 "$here"/pc2e-backup.service "$here"/pc2e-backup.timer \
    "$here"/pc2e-backup-check.service "$here"/pc2e-backup-check.timer /etc/systemd/system/
[[ -f /etc/pc2e-backup.env ]] || install -m 0600 /dev/null /etc/pc2e-backup.env

systemctl daemon-reload
systemctl enable --now pc2e-backup.timer pc2e-backup-check.timer
systemctl start pc2e-backup.service
systemctl start pc2e-backup-check.service

systemctl list-timers 'pc2e-backup*' --no-pager
ls -l /var/backups/pc2e/daily
