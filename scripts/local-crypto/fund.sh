#!/usr/bin/env bash
#
# Simulates an incoming deposit by minting mock USDC/USDT to a user's deposit
# address. The mint emits a Transfer the backend's deposit monitor detects and,
# after the configured confirmations, credits to the USD ledger.
#
#   ./fund.sh <deposit-address> <amount-usd> [usdc|usdt]
set -euo pipefail

if [ "$#" -lt 2 ]; then
  echo "usage: $0 <deposit-address> <amount-usd> [usdc|usdt]" >&2
  exit 1
fi

cd "$(dirname "$0")/../.."

ADDR="$1"
AMOUNT_USD="$2"
TOKEN="${3:-usdc}"
RPC="${RPC:-http://localhost:8545}"
# Anvil account #0 — funds the mint transaction.
KEY="0xac0974bec39a17e36ba4a6b4d238ff944bacb478cbed5efcae784d7bf4f2ff80"

case "$TOKEN" in
  usdc) CONTRACT="${ETH_USDC_CONTRACT:-0x5FbDB2315678afecb367f032d93F642f64180aa3}" ;;
  usdt) CONTRACT="${ETH_USDT_CONTRACT:-0xe7f1725E7734CE288F8367e1Bb143E90bb3F0512}" ;;
  *) echo "unknown token '$TOKEN' (expected usdc or usdt)" >&2; exit 1 ;;
esac

# 6 decimals: amount * 1_000_000, floored to an integer.
UNITS="$(awk "BEGIN { printf \"%.0f\", $AMOUNT_USD * 1000000 }")"

echo "→ Minting $AMOUNT_USD $TOKEN ($UNITS units) to $ADDR ..."
docker compose exec -T anvil cast send "$CONTRACT" \
  "mint(address,uint256)" "$ADDR" "$UNITS" \
  --rpc-url "$RPC" --private-key "$KEY" >/dev/null

echo "✔ Sent. The deposit monitor polls every 5s; the balance lands after 1 confirmation."
