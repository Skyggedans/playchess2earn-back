# The CI runner

> Since EG-729 the same two runners can live on the stand VM instead, which is
> always on: `docs/gcp-stand.md`, "The tests run here too". Only one machine
> may serve the `pc2e` and `pc2e-host` tags at a time; pause the other's.

Both repos' pipelines (`.gitlab-ci.yml` here and in `playchess2earn-front`) run
on one self-hosted runner: a developer's workstation with Docker, not GitLab's
shared runners. The group is on the Free plan, whose ~400 compute minutes a
month would not cover a fortnight of front test runs alone (~25 min each on a
small shared runner).

What that means in practice:

- **CI runs only while the machine is on.** A job no runner picks up within
  the hour is dropped, which is why the schedules below sit in working hours.
- **One job at a time** (`concurrent = 1`), each capped at 10 GB. The machine's
  swap sits full and earlyoom kills the largest JVM under ~6.5 GB available, so
  a local `./gradlew test` beside a CI suite can take either of them down.
- **The web E2E and a local `tool/e2e_web.sh` cannot run at once.** Both use
  the same container names (`pc2e-e2e-*`) and ports (18080/18090/15432/16379/
  18545) on this host, and each one's teardown removes the other's containers.
- **Every job sees the Docker socket**, which is root on the machine. That is
  acceptable for two developers on private repos, and is why both runners are
  *protected*: they run pipelines of protected branches (`master`/`main`) only,
  never of a branch someone just pushed.

## Install

```bash
mkdir -p ~/.local/bin ~/.gitlab-runner ~/.config/systemd/user
curl -fL -o ~/.local/bin/gitlab-runner \
  https://gitlab-runner-downloads.s3.amazonaws.com/latest/binaries/gitlab-runner-linux-amd64
chmod +x ~/.local/bin/gitlab-runner
cp deploy/gitlab-runner/config.toml.example ~/.gitlab-runner/config.toml
chmod 600 ~/.gitlab-runner/config.toml
cp deploy/gitlab-runner/gitlab-runner.service ~/.config/systemd/user/
```

The user has to be in the `docker` group (`id -nG`).

## Register

In the group, **Build → Runners → New group runner**, twice (group runners
need the group's Owner role):

| Runner      | Tags        | Protected | Run untagged jobs |
|-------------|-------------|-----------|-------------------|
| `pc2e`      | `pc2e`      | yes       | no                |
| `pc2e-host` | `pc2e-host` | yes       | no                |

Each one shows a `glrt-…` token once. Put it into the matching `token =` line
of `~/.gitlab-runner/config.toml`; with an authentication token no
`gitlab-runner register` call is needed. Then:

```bash
systemctl --user daemon-reload
systemctl --user enable --now gitlab-runner
loginctl enable-linger "$USER"   # keep it running with nobody logged in
journalctl --user -u gitlab-runner -f
```

Both runners should turn green in the group's runner list within a minute.

## Project settings

Every project is private, so a job token reaches another project only when
that project allows it: **Settings → CI/CD → Job token permissions**, add the
group `playchess2earn` in:

- `dartchess` — the front clones it as a submodule;
- `scalachess-wrapper` — the back clones it as a submodule;
- `playchess2earn-back` — nothing reads it with a job token today; kept so a
  future cross-project clone works without another trip to the settings.

The front's web E2E does **not** download the back's artifacts: on GitLab Free
a job token cannot read another project's artifacts (Premium only — the call
answers 404). The back's `e2e` job instead leaves the newest green build — the
jar with the `scripts/` and `e2e/` of its commit — in `/ci-cache/back-green`,
and the front's `e2e-web` copies it from there.

**Build → Pipeline schedules** in `playchess2earn-front`, both on `master`:

| Description (the job matches its start)       | Cron (Europe/Berlin) |
|-----------------------------------------------|----------------------|
| `Replay property test, 100 games per variant` | `30 12 * * 1,4`      |
| `Web E2E against the newest green backend`    | `0 13 * * 1-5`       |

No schedule variables: the project keeps GitLab's default that nobody may
set pipeline variables, so the jobs tell the two schedules apart by
`$CI_PIPELINE_SCHEDULE_DESCRIPTION`. Keep the descriptions' first words.

## What persists

The `pc2e-ci-cache` Docker volume, mounted at `/ci-cache` in every job: the
Gradle home (dependencies and build cache), the pub cache, the scalachess
publish per wrapper commit (`ci/scalachess-m2.sh` in this repo), sbt's caches,
Playwright's Chromium, and the newest green backend (`back-green/`).
`docker volume rm pc2e-ci-cache` resets all of it; the next runs are cold (the
back's adds ~2 min of sbt), and the front's web E2E fails with "no green
backend" until the back has had a green pipeline on `main` again.

The CI images `pc2e-back-ci:latest` and `pc2e-front-ci:latest` live only in
this Docker daemon. Each pipeline's first job rebuilds its repo's image from
`ci/Dockerfile`, which is a no-op from the layer cache when nothing changed. A
`docker system prune -a` only costs the next pipeline that rebuild (the front's
takes ~5 min: it clones and precaches Flutter).
