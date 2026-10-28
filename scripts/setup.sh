#!/usr/bin/env bash
# One-shot setup of a fresh clone. Safe to re-run.
set -euo pipefail
cd "$(dirname "$0")/.."

# 1. The scalachess-wrapper submodule. Gradle resolves
#    com.playchess2earn:scalachess-wrapper_3, scalachess_3 and scalalib-core_3
#    from mavenLocal() and nowhere else, so nothing builds before step 2 — and
#    the failure reads like a network problem when it is not one.
git submodule update --init --recursive

# 2. Publish the Scala artifacts into ~/.m2. Needs sbt and JDK 21. Minutes, once.
(cd scalachess-wrapper && JAVA_OPTS='-Xmx3g -Xss4m' sbt -batch publishM2)

# 3. Local environment. .env is gitignored and holds real secrets; .env.example
#    documents every key. Five have no default and the stack refuses to start
#    without them: POSTGRES_USER, POSTGRES_PASSWORD, JWT_SECRET_KEY and the two
#    SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_GOOGLE_CLIENT_* values. Ask the
#    repository owner for working dev values.
cp -n .env.example .env || true

# 4. The pre-commit hook (tools/check_module_boundaries.sh). core.hooksPath is
#    local config and is never cloned, so this line is the only thing that
#    installs it.
git config core.hooksPath .githooks

chmod +x gradlew

echo
echo "Setup done. Next:"
echo "  ./gradlew gameRulesTest   # seconds — the game-rules contract alone"
echo "  ./gradlew test            # the real gate; needs Docker for Testcontainers"
echo
echo "Working with a coding agent here? The harness this repository is written"
echo "for — skills, plugins, MCP servers — installs separately, because none of"
echo "it belongs in a build:"
echo "  bash scripts/setup-agent.sh          # install what is missing"
echo "  bash scripts/setup-agent.sh --check  # report only"
