#!/usr/bin/env bash
#
# Host helper: start Anvil and deploy the mock tokens onto it. Only needed when
# you run the backend on the host (SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun)
# rather than as the `pc2e` container — the full `docker compose up -d` already
# runs the `anvil-deployer` service for you.
set -eu

cd "$(dirname "$0")/../.."

echo "→ Starting Anvil ..."
docker compose up -d anvil

echo "→ Deploying mock tokens (idempotent) ..."
docker compose run --rm anvil-deployer

cat <<'EOF'

Next: start the backend with the dev profile, then simulate a deposit.
   SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun
   # open the Wallet, copy your ETH deposit address, then:
   ./scripts/local-crypto/fund.sh <deposit-address> 250 usdc
EOF
