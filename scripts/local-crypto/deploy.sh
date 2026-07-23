#!/usr/bin/env bash
#
# Deploys the mock USDC/USDT tokens onto the target chain. Idempotent: if the
# deterministic addresses already carry code, it does nothing. Runs INSIDE the
# Foundry image (forge/cast on PATH) — used by the `anvil-deployer` compose
# service (RPC=http://anvil:8545) and by setup.sh for a host-only Anvil.
set -eu

RPC="${RPC:-http://localhost:8545}"
# Anvil account #0 — deployer and hot wallet.
KEY="${DEPLOYER_KEY:-0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80}"
ROOT="${ROOT:-/work}"
USDC_ADDR="0x5FbDB2315678afecb367f032d93F642f64180aa3"
USDT_ADDR="0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512"

echo "→ Waiting for chain at $RPC ..."
until cast block-number --rpc-url "$RPC" >/dev/null 2>&1; do
  sleep 1
done

if [ "$(cast code "$USDC_ADDR" --rpc-url "$RPC" 2>/dev/null || echo 0x)" != "0x" ]; then
  echo "✔ Mock tokens already present at the deterministic addresses — skipping."
  exit 0
fi

deploy() {
  forge create --root "$ROOT" src/MockErc20.sol:MockErc20 \
    --rpc-url "$RPC" --private-key "$KEY" --broadcast \
    --constructor-args "$1" "$2" | grep "Deployed to:" | awk '{ print $3 }'
}

echo "→ Deploying MockErc20 (USDC) ..."
USDC="$(deploy 'USD Coin' 'USDC')"
echo "→ Deploying MockErc20 (USDT) ..."
USDT="$(deploy 'Tether USD' 'USDT')"
echo "✔ USDC=$USDC  USDT=$USDT"

if [ "$USDC" = "$USDC_ADDR" ] && [ "$USDT" = "$USDT_ADDR" ]; then
  echo "✔ Match the addresses baked into application-dev.yml."
else
  echo "⚠ Differ from dev defaults — set ETH_USDC_CONTRACT=$USDC and ETH_USDT_CONTRACT=$USDT"
fi
