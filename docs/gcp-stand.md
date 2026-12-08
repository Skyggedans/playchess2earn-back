# The Google Cloud trial stand

A full copy of the production stack on one Compute Engine VM, paid for out of
Google Cloud's $300 / 90-day free trial. It exists to run the platform
somewhere public without a hosting bill — a soak stand, a demo host, and a
rehearsal of the production topology.

It was built as a stand, not as production. **Since the Hetzner host was
retired on 2026-10-18 it serves the live site:** `playchess2earn.com`,
`api.playchess2earn.com` and `livekit.playchess2earn.com` all resolve to it, and
it runs on the restored production data. Treat it as production until a real
host exists. The trial's billing account still closes on day 91 and takes the
VM and its disk with it — see [Day 91](#day-91). The DNS and TLS steps below
record the original `stand.*` bring-up.

## Why one VM, and why nothing managed

The production overlay keeps Postgres, Redis and the Artemis HA pair in Docker,
and the stand keeps them there too:

- **Artemis has no managed equivalent anywhere.** Amazon MQ runs ActiveMQ
  Classic 5.x, not Artemis; Google Cloud has no JMS/STOMP broker at all. The
  replication pair and its ZooKeeper arbiter stay self-hosted whatever the
  provider — so "move it to managed services" is not on the table for the piece
  that matters most.
- **Cloud SQL would cost about a quarter of the credit** (~$50/month for 1 vCPU
  / 3.75 GB) and buy the stand nothing a container does not already do, while
  making it a worse rehearsal of production.
- **Recordings are off.** Egress and MinIO sit behind the `recordings` and
  `minio` profiles and the platform does not use them yet, so there is no object
  store to replace and no bucket to provision.

What is left is the prod compose set, unchanged, driven by `scripts/deploy.sh`.
The stand's whole configuration is a `.env` delta
(`deploy/gcp-stand/env.gcp.example`), a host nginx config
(`deploy/gcp-stand/nginx.conf`) and the firewall.

## The machine

**e2-standard-8 — 8 vCPU, 32 GB.** Both the right size and the ceiling:

- The stack needs roughly 15 GB at rest (two pc2e replicas at 3 GB, Postgres,
  Redis, three Artemis/ZooKeeper JVMs, the analysis engine, LiveKit, Traefik,
  the two nginx load balancers, Prometheus and Grafana), and `gradle bootJar`
  with the Kotlin daemon wants several GB more on top. 16 GB does not fit both.
- **A trial project is capped at 8 vCPU per region and will not be granted an
  increase** — trial accounts cannot request quota changes. e2-standard-8 spends
  that cap exactly, so there is no second VM: the engine pool shares this host.
  Spot VMs count against the same quota, so they are not a way around it.

## Cost, and the one decision that matters

List prices, europe-west4, October 2026 — check the
[pricing calculator](https://cloud.google.com/products/calculator) before
committing, and note that spot rates move daily and vary several-fold by region.

| | Compute | Disk 100 GB | Static IP | Egress (budget) | **90 days** |
|---|---|---|---|---|---|
| On-demand, 24/7 (2160 h) | ~$583 | $30 | $15 | $50 | **~$678** |
| On-demand, 10 h × 5 days/week (~650 h) | ~$176 | $30 | $15 | $50 | **~$271** |
| Spot, 24/7 | ~$216 (seen $86–346) | $30 | $15 | $50 | **~$311** |

**Run it on-demand and stop it when it is idle.** That is the only scenario that
comfortably fits $300 for the whole 90 days, and it costs nothing in
reliability. Left up 24/7 on-demand, the credit runs out around day 40.

Spot at 24/7 also roughly fits, but it buys that with preemption — Google takes
the capacity back whenever it wants — and its price range is wide enough that
the plan can slip. Use it for a stretch when the stand genuinely has to stay up
unattended (a weekend load test), not as the default.

Stopping the VM still bills the boot disk and the reserved address, about
$17/month together. That is the floor.

```bash
scripts/gcp-stand.sh stop     # end of the day
scripts/gcp-stand.sh start    # next morning
```

## Bringing it up

### 1. The VM

```bash
gcloud auth login
gcloud config set project <your-trial-project>
scripts/gcp-stand.sh create            # add --spot only if you accept preemption
scripts/gcp-stand.sh ip                # the address the DNS records need
```

`create` reserves a static address, opens two firewall rules scoped to the
stand's network tag — 80/443 for nginx, 7881/TCP and the UDP media range for
LiveKit — and boots Ubuntu 24.04 with `deploy/gcp-stand/startup.sh` as its
startup script. That script installs Docker from Docker's own repository (the
compose files use the `!reset` and `!override` merge tags, which need Compose
v2.24+; Ubuntu's package is older and cannot parse `docker-compose.prod.yml`),
creates the `pc2e_edge` network both compose projects attach to, adds a 4 GB
swap file as build headroom, and installs nginx and certbot.

The default UDP range is only 20 ports — that is 20 concurrent media sessions.
Widening it is two matching changes: `LIVEKIT_RTC_PORT_RANGE_END` in the
stand's `.env` (what LiveKit binds) and the firewall rule (what reaches it).
`create` runs from your workstation, where the local `.env` is the dev one, so
pass the range explicitly and let it rebuild the rule:

```bash
gcloud compute firewall-rules delete pc2e-stand-livekit
STAND_RTC_END=50199 scripts/gcp-stand.sh create
```

`create` is safe to re-run — it leaves whatever already exists alone.

### 2. DNS

Point three names at the address:

```
stand.playchess2earn.com            A   <ip>
api.stand.playchess2earn.com        A   <ip>
livekit.stand.playchess2earn.com    A   <ip>
```

Wait for them to resolve before running certbot — the http-01 challenge needs
them live.

### 3. The checkouts

The startup script stops short of cloning: that needs a GitLab credential —
a read-only deploy key enabled on back, front and `scalachess-wrapper`, kept
in each deployer's `~/.ssh/gitlab_deploy` with a `Host gitlab.com` entry in
`~/.ssh/config`.

The checkouts live in `/opt/pc2e`, owned by the `pc2e` group, so every
developer deploys as themselves (EG-700). Not in a personal home: the database
is a bind mount inside the checkout, and a second deployer could not reach it.

```bash
scripts/gcp-stand.sh ssh
cloud-init status --wait && docker compose version   # 2.24 or newer

sudo groupadd -f pc2e && sudo usermod -aG pc2e "$USER"   # each deployer; log in again
sudo install -d -o root -g pc2e -m 2775 /opt/pc2e /var/backups/pc2e
cd /opt/pc2e

# Side by side — deploy.sh defaults WEB_CHECKOUT to ../playchess2earn
git clone --config core.sharedRepository=group git@gitlab.com:playchess2earn/playchess2earn-back.git
git clone --config core.sharedRepository=group git@gitlab.com:playchess2earn/playchess2earn-front.git playchess2earn
cd playchess2earn-back
git submodule update --init --recursive              # scalachess-wrapper
for d in /opt/pc2e/playchess2earn-back /opt/pc2e/playchess2earn-back/scalachess-wrapper /opt/pc2e/playchess2earn; do
    sudo git config --system --add safe.directory "$d"
done
```

On the current stand the front checkout is `playchess2earn-front`, and the
back's `.env` points `WEB_CHECKOUT` at it.

### 4. The environment

```bash
cp .env.example .env
# then apply every key from deploy/gcp-stand/env.gcp.example on top
```

Generate every secret fresh — this host is on the public internet. Two that
bite if missed:

- **`LIVEKIT_NODE_IP` must be the VM's external address.** On GCE that address
  is 1:1 NAT and never appears on the NIC, so it cannot be discovered; the
  overlay advertises it explicitly and leaves `use_external_ip: false`. Wrong
  value and ICE completes while media stalls.
- **`LIVEKIT_KEY` / `LIVEKIT_SECRET`.** The SFU falls back to the `devkey` pair
  silently when they are unset, while pc2e does not — the two sides then stop
  trusting each other with no error that says so.

**Keys as files, not variables (EG-698).** The hot-wallet keys and the
master mnemonic are better kept out of `.env`, where `docker inspect` and
`/proc/<pid>/environ` show them. Put each one in `secrets/` beside `.env`, in a
file named like its variable, then delete the variable from `.env`. The app
container mounts that directory read-only at `/run/secrets` and reads it as a
config tree:

```bash
install -d -m 0750 secrets
install -m 0400 /dev/stdin secrets/ETH_HOT_WALLET_PRIVATE_KEY   # paste, then Ctrl-D
# likewise TRX_HOT_WALLET_PRIVATE_KEY, CRYPTO_MASTER_MNEMONIC, CRYPTO_MNEMONIC_PASSPHRASE
chmod 600 .env
```

While a variable is still set, it wins over the file. Once the keys have
lived in a plaintext `.env`, rotate them before real money moves. A KMS or
Secret Manager provider is the next step after files.

Also copy `credentials.json` across: gorush mounts it for FCM (the backend
itself no longer reads it, EG-888); `.dockerignore` keeps it out of the image on
purpose.

### 5. TLS

```bash
sudo cp deploy/gcp-stand/nginx.conf /etc/nginx/sites-available/pc2e-stand
sudo sed -i 's/stand\.playchess2earn\.com/<your domain>/g' /etc/nginx/sites-available/pc2e-stand
sudo ln -sf /etc/nginx/sites-available/pc2e-stand /etc/nginx/sites-enabled/pc2e-stand
sudo nginx -t && sudo systemctl reload nginx
sudo certbot --nginx -d stand.playchess2earn.com \
                     -d api.stand.playchess2earn.com \
                     -d livekit.stand.playchess2earn.com
```

Host nginx owns :80 and :443, so Traefik takes a loopback port —
`TRAEFIK_HTTP_PORT=127.0.0.1:8081` — and nginx proxies to it, passing the
original `Host` through. Traefik routes on `Host(${API_DOMAIN})`; a rewritten
Host matches no router and the whole API answers 404.

### 6. Up

```bash
scripts/deploy.sh --web
```

The normal production path: pre-flight the merged config, tag for rollback,
build, recreate, wait for both replicas' readiness, play the canary game, verify
through the public API.

### 7. Push to deploy

After that, a green push deploys itself (EG-706). The `deploy-stand` job of
both pipelines runs `scripts/deploy.sh --force` here (`--web` from the front)
on a GitLab runner installed on the stand itself.

1. In GitLab, open the `playchess2earn` group and go to **Build → Runners →
   New group runner**. Set the tag `stand`, leave "Run untagged jobs" off, and
   tick **Protected**, so that only `main` and `master` reach it. Copy the
   `glrt-` token.
2. On the stand, from the back checkout, run
   `sudo bash deploy/gcp-stand/runner.sh glrt-…`. It installs
   `gitlab-runner` (shell executor), adds it to `docker` and `pc2e`, gives it
   its own copy of the deploy key, and registers it as `pc2e-stand`.

A push that the `workflow: changes` filter skips (compose, deploy files, docs)
runs no pipeline, so it still needs a manual deploy.

### 8. The tests run here too

The `ci-image`, `test` and `e2e` jobs are tagged `pc2e` and `pc2e-host`. They
used to run only on a developer's workstation
(`deploy/gitlab-runner/README.md`), and with that machine off every pipeline
waited an hour and was cancelled, so nothing deployed. The stand is always on,
and it takes those jobs as well (EG-729).

1. In GitLab, in the same **Build → Runners**, create two more group runners:
   tag `pc2e` and tag `pc2e-host`, both **Protected**, "Run untagged jobs" off.
   Each shows its `glrt-` token once.
2. **Pause the workstation's `pc2e` and `pc2e-host` runners** in that list.
   Two machines must not serve the same tags at once: the CI images and
   `/ci-cache/back-green` live in one Docker daemon, and a pipeline whose jobs
   land on two of them fails. To hand CI back to the workstation, pause the
   stand's two and resume its own.
3. On the stand, from the back checkout, run
   `sudo bash deploy/gcp-stand/ci-runner.sh` and paste the two tokens when it
   asks. It adds two docker-executor runners, `pc2e-ci` and `pc2e-ci-host`, to
   `/etc/gitlab-runner/config.toml`, with the settings of
   `deploy/gitlab-runner/config.toml.example`, and keeps a copy of the file as
   it was.

A test job may use up to 10 GB and several cores while it runs; the site stays
up but is slower for those minutes. The first pipelines are cold: they build
the two CI images and fill the Gradle and pub caches. The front's scheduled web
E2E needs a green back pipeline to have run here first.

## The test-money site

`test.playinchess.com` runs beside the real site on this VM as the compose
project `pc2e-test`, on Sepolia and Nile, with a database of its own (EG-853).
How to bring it up, what it shares with the real site and what it does not,
and every money setting on both sites: [money-setup.md](money-setup.md).

## Backups and restore

The database is a bind mount at `<checkout>/data` on the boot disk. It is
backed up three ways (EG-699), and each one covers a loss the others do not:

- **Nightly logical dump.** `scripts/backup-db.sh` runs at 03:15 UTC from a
  systemd timer. It writes `/var/backups/pc2e/daily/chess-<time>.dump` and
  keeps a Sunday copy under `weekly/`. It retains 7 daily and 4 weekly copies,
  and a dump counts only once `pg_restore` can read it back. Install it once
  with `sudo deploy/gcp-stand/install-backup.sh`.
- **Off the VM.** Set `BACKUP_BUCKET=gs://<bucket>` in `/etc/pc2e-backup.env`
  (mode 0600) and every dump is also copied there. Use a bucket in another
  region, with a lifecycle rule that deletes objects after 35 days. The VM's
  service account needs `roles/storage.objectCreator` on it.
- **Disk snapshots.** A daily snapshot schedule on the boot disk covers
  everything else on it too: `.env`, `credentials.json`, the checkouts.

  ```bash
  gcloud compute resource-policies create snapshot-schedule pc2e-daily \
      --region europe-west4 --daily-schedule --start-time 02:00 \
      --max-retention-days 14 --on-source-disk-delete keep-auto-snapshots
  gcloud compute disks add-resource-policies pc2e-stand \
      --zone europe-west4-a --resource-policies pc2e-daily
  ```

The age check (`pc2e-backup-check.timer`, hourly) fails once the newest dump
is more than 26 h old. It shows in `systemctl --failed` and
`journalctl -u pc2e-backup-check`. It is not routed to Telegram until
Alertmanager has its chat id.

Point-in-time recovery (WAL archiving with pgBackRest or WAL-G) is not set up.
Until it is, the most a lost disk can cost is a day of play.

### Restore

`scripts/restore-db.sh` only ever restores into a database that does not
exist yet, so it cannot overwrite live data. Restore next to the live
database, check the result, then swap:

```bash
cd /opt/pc2e/playchess2earn-back
scripts/restore-db.sh /var/backups/pc2e/daily/chess-<time>.dump chess_restored   # prints row counts
docker compose stop pc2e                                                      # the app lets go of chess
docker exec playchess2earn-back-postgres-1 psql -U postgres -d postgres \
    -c 'alter database chess rename to chess_broken' \
    -c 'alter database chess_restored rename to chess'
scripts/deploy.sh --force --skip-build                                        # back up, readiness, canary
```

From the bucket, first run
`gcloud storage cp gs://<bucket>/daily/chess-<time>.dump /tmp/`.

Rehearsed on 2026-11-09 against a throwaway Postgres 18: backup, read-back
check, restore into a new name, the refusal to restore over an existing
database, pruning, and the stale-backup check.

## Day 91

When the trial ends — or the $300 is spent — the billing account closes, the
project's resources stop and are then deleted. **The database is a bind mount at
`<checkout>/data` on the boot disk and goes with it.**

Before then, either upgrade the billing account to paid (unused credit stays
usable until it expires 90 days after signup), or take the data out:

```bash
scripts/gcp-stand.sh ssh
cd playchess2earn-back
docker compose exec -T postgres pg_dump -U postgres chess | zstd > /tmp/stand.sql.zst
# then, locally:
gcloud compute scp pc2e-stand:/tmp/stand.sql.zst . --zone=europe-west4-a
```

Do not spend this trial on the account you intend to take into the Google for
Startups Cloud Program — confirm with them that the trial does not affect
eligibility before burning it.

## Teardown

```bash
scripts/gcp-stand.sh destroy
```

Deletes the VM and its boot disk, both firewall rules and the reserved address.
It asks for the stand's name first, because the disk holds the database.
