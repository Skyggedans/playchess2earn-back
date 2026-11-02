# The image every job in .gitlab-ci.yml runs in, except `ci-image` itself,
# which builds it on the runner (`docker build ci/`) at the start of every
# pipeline. It is never pushed anywhere: an unchanged file rebuilds from
# Docker's layer cache in a second, a changed one is rebuilt and retagged
# before the jobs that use it start.
#
# The JDK the suite and the boot jar run on; the sbt launcher for the
# scalachess-wrapper publish (ci/scalachess-m2.sh, cold path only); k6 for the
# protocol e2e; and what the e2e job's own steps call (psql, jq, curl, openssl).
FROM eclipse-temurin:21-jdk-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ca-certificates curl git jq openssl postgresql-client \
    && rm -rf /var/lib/apt/lists/*

# The launcher only: the wrapper's project/build.properties picks the sbt it
# actually runs.
ARG SBT_VERSION=1.12.11
RUN curl -fsSL "https://github.com/sbt/sbt/releases/download/v${SBT_VERSION}/sbt-${SBT_VERSION}.tgz" \
        | tar -xz -C /opt \
    && ln -s /opt/sbt/bin/sbt /usr/local/bin/sbt

# The tag scripts/canary.sh runs in Docker; move the two together. Unpinned,
# this would be k6's latest, a major nothing here has run.
COPY --from=grafana/k6:1.8.1 /usr/bin/k6 /usr/local/bin/k6
