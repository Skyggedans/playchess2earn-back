#!/usr/bin/env bash
#
# Deploys the mock USDC/USDT tokens onto the local Anvil node. Run once, right
# after `docker compose up -d anvil`, before the backend starts. Uses forge/cast
# inside the Anvil container, so only Docker is required on the host.
set -euo pipefail

RPC="${RPC:-http://localhost:8545}"
# Anvil account #0 — deployer and hot wallet.
KEY="0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"

anvil_exec() { docker compose exec -T anvil "$@"; }

echo "→ Waiting for Anvil at $RPC ..."
until anvil_exec cast block-number --rpc-url "$RPC" >/dev/null 2>&1; do
  sleep 1
done

deploy() {
  anvil_exec forge create --root /work src/MockErc20.sol:MockErc20 \
    --rpc-url "$RPC" --private-key "$KEY" --broadcast \
    --constructor-args "$1" "$2" \
    | grep "Deployed to:" | awk '{ print $3 }'
}

echo "→ Deploying MockErc20 (USDC) ..."
USDC="$(deploy 'USD Coin' 'USDC')"
echo "→ Deploying MockErc20 (USDT) ..."
USDT="$(deploy 'Tether USD' 'USDT')"

cat <<EOF

✔ Deployed:
   USDC = $USDC
   USDT = $USDT

On a fresh Anvil these match the deterministic defaults baked into
application-dev.yml (account #0, nonces 0 and 1):
   USDC = 0x5FbDB2315678afecb367f032d93F642f64180aa3
   USDT = 0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512

If yours differ (Anvil wasn't fresh), export these before starting the backend:
   export ETH_USDC_CONTRACT=$USDC
   export ETH_USDT_CONTRACT=$USDT

Next: start the backend with SPRING_PROFILES_ACTIVE=dev, open the Wallet, copy
your deposit address, then simulate a deposit:
   ./scripts/local-crypto/fund.sh <deposit-address> 250 usdc
EOF
