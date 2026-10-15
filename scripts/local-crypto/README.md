# Local money & crypto sandbox

Run the full money stack — the off-chain USD ledger **and** the on-chain
ETH deposit/withdraw flow — entirely on your machine against a local
[Anvil](https://book.getfoundry.sh/anvil/) node. No public testnet, no faucets,
no external RPC, no real keys.

Everything here is gated behind the **`dev` Spring profile** and Anvil's
**public default mnemonic**. None of it exists in any other profile, and none of
the keys are secret. **Never point this at a real chain or real funds.**

---

## Quick start — one command

The dev compose stack (`docker-compose.yml` + auto-loaded `docker-compose.override.yml`)
brings up **everything** needed for money on the local testnet:

```bash
docker compose up -d --build
```

This starts Postgres, Redis and:

- **`anvil`** — the local Ethereum node (chain-id 31337, 2s blocks, Anvil's
  default mnemonic) on `:8545`.
- **`anvil-deployer`** — a one-shot that waits for Anvil, deploys the two mock
  tokens at the deterministic addresses the dev config expects, then exits.
  Idempotent, so re-running `up` is a no-op.
- **`pc2e`** — the backend under `SPRING_PROFILES_ACTIVE=dev`: `money.enforce=on`
  and the ETH crypto path pointed at `http://anvil:8545`. It waits for the
  deployer to finish.

A block explorer (**Otterscan**) comes up with the stack — browse blocks,
transactions, ERC-20 transfers and traces at **http://localhost:5100** (or
http://explorer.pc2e.localhost).

Then either seed a balance directly (no chain) or run a real deposit:

```bash
# Layer A — seed a USD balance without any chain (see below)
curl -X POST http://localhost:8080/dev/wallet/credit \
  -H "Authorization: Bearer $JWT" -H 'Content-Type: application/json' \
  -d '{"amountUsd": 500}'

# Layer B — a real on-chain deposit: Wallet → Deposit → copy the ETH address, then
./scripts/local-crypto/fund.sh <deposit-address> 250 usdc
```

---

## The two layers of "money"

| Layer | What it is | How to exercise it |
|-------|------------|--------------------|
| **A. Off-chain ledger + game economy** | `MoneyService` reserve → settle → rake. Gated by `money.enforce` (on in dev). | Seed a balance via `POST /dev/wallet/credit`, then play a paid game. No chain needed. |
| **B. On-chain deposit / sweep / withdraw** | Real ERC-20 `Transfer` detection, crediting, sweeps, withdrawal sends. | `fund.sh` a deposit address, then withdraw from the Wallet. |

---

## Layer A — game economy, no chain

`POST /dev/wallet/credit` (dev profile only) tops up a USD balance without a
deposit, so you can exercise the stake loop immediately. It's authenticated —
grab your JWT from the app (the `Authorization: Bearer …` on any API call):

```bash
# credit yourself (the token's user)
curl -X POST http://localhost:8080/dev/wallet/credit \
  -H "Authorization: Bearer $JWT" -H 'Content-Type: application/json' \
  -d '{"amountUsd": 500}'

# or credit someone by nickname
curl -X POST http://localhost:8080/dev/wallet/credit \
  -H "Authorization: Bearer $JWT" -H 'Content-Type: application/json' \
  -d '{"nickname": "opponent", "amountUsd": 500}'
```

Seed two accounts, play a paid game, and watch the ledger move on the Balance
tab. `/dev/wallet/credit` writes a normal `ADJUSTMENT` row — seeded funds behave
exactly like earned ones.

## Layer B — full on-chain deposit / sweep / withdraw

With the stack up (`docker compose up -d`):

1. **Deposit address**: app → Wallet → Deposit → copy the ETH address. (It
   derives at `m/44'/60'/0'/0/{yourUserId}` from Anvil's mnemonic, i.e. it *is*
   Anvil account #yourUserId.)
2. **Simulate a deposit**:
   ```bash
   ./scripts/local-crypto/fund.sh <deposit-address> 250 usdc
   ```
   The monitor polls every 5s and credits after 1 confirmation; the balance
   appears as a `CRYPTO_DEPOSIT`.
3. **Sweep** runs automatically (every 10s in dev): it gas-funds the deposit
   address from the hot wallet and moves the tokens to the hot wallet
   (`CryptoDeposit` → `SWEPT`).
4. **Withdraw** from the Wallet form: dev auto-approves and the hot wallet
   (Anvil account #0, 10000 ETH for gas) signs and sends the transfer on-chain.

---

## Alternative: backend on the host, chain in Docker

If you run the backend via Gradle instead of the `pc2e` container:

```bash
./scripts/local-crypto/setup.sh          # starts Anvil + deploys the mocks
SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun
```

`application-dev.yml` defaults `ETH_RPC_URL` to `http://localhost:8545`, which
the host reaches via Anvil's published port.

---

## The committed bytecode (MockErc20.bin)

`MockErc20.bin` is `src/MockErc20.sol`'s creation code as one `0x…` hex line:
solc 0.8.35, optimizer off, EVM osaka, both versions pinned in `foundry.toml`.
`scripts/e2e-stack.sh` (with `E2E_CHAIN=anvil`, see `docs/e2e.md`) deploys it
with `cast send --create`, the constructor's ABI-encoded arguments appended, so
the E2E stand needs no forge, no solc and no compiler download. The dev stack's
`deploy.sh` still compiles with `forge create`.

Regenerate it after editing the contract (forge on the host, or in the Foundry
image as below):

```bash
cd scripts/local-crypto
docker run --rm -v "$PWD":/work -w /work --entrypoint forge ghcr.io/foundry-rs/foundry:latest build
jq -r .bytecode.object out/MockErc20.sol/MockErc20.json > MockErc20.bin
```

With the source and `foundry.toml` unchanged, that reproduces the file byte for
byte.

---

## Reset

```bash
docker compose rm -sf anvil && docker compose up -d anvil anvil-deployer
```
A fresh Anvil restores the deterministic token addresses. Ledger balances live
in Postgres — reset that separately for a clean slate there.

---

## Caveats

- **ETH only.** TRON has no easy local node; test it against TronGrid Nile/Shasta
  separately if needed.
- Mock tokens are fixed at **6 decimals** to match the config.
- Deterministic token addresses require deploying onto a **fresh** Anvil before
  any other transaction from account #0 — which is exactly what `anvil-deployer`
  does on a fresh chain.
- `money.enforce` is **on** in dev, so paid games require a funded balance (seed
  one via `/dev/wallet/credit`). Free games are unaffected.
- To run the rest of the stack with **no money at all**, put these in `.env` —
  no need to edit `application-dev.yml`:
  ```bash
  MONEY_ENFORCE=false        # stakes stop moving balances; hasMoneyOnBalance is always true
  PUZZLE_PAID_MODES=false    # ANDed with the above anyway
  CRYPTO_ETH_ENABLED=false   # no deposit polling, no addresses issued, /wallet/networks empty
  ```
  `MONEY_ENFORCE=false` alone is not quite enough: `credit` is deliberately not
  enforce-gated, so with the ETH path still on, an Anvil deposit (or
  `/dev/wallet/credit`) keeps moving a real balance. Anvil still starts either
  way — `pc2e` depends on the deployer — the backend simply ignores it.
