# Local money & crypto sandbox

Run the full money stack — the off-chain USD ledger **and** the on-chain
ETH deposit/withdraw flow — entirely on your machine against a local
[Anvil](https://book.getfoundry.sh/anvil/) node. No testnet, no faucets, no
external RPC, no real keys.

Everything here is gated behind the **`dev` Spring profile** and Anvil's
**public default mnemonic**. None of it exists in any other profile, and none of
the keys are secret. **Never point this at a real chain or real funds.**

---

## The two layers of "money"

| Layer | What it is | What you need |
|-------|------------|---------------|
| **A. Off-chain ledger + game economy** | `MoneyService` reserve → settle → rake. Gated by `money.enforce`. | Just `SPRING_PROFILES_ACTIVE=dev` + a seeded balance (`/dev/wallet/credit`). No chain. |
| **B. On-chain deposit / withdraw** | Real ERC-20 `Transfer` detection, crediting, sweeps, withdrawal sends. | Anvil + the mock tokens below. |

Do **Layer A** if you only want to see stakes move between players. Do **Layer
B** for the full deposit → balance → withdraw round trip.

---

## Prerequisites

- **Docker** (Anvil, `forge` and `cast` all run inside the `anvil` container —
  you don't need Foundry on the host).
- The usual local backend deps (Postgres, Redis) from `docker-compose.yml`.
- First `setup.sh` run compiles the mock contract, which downloads `solc` inside
  the container — needs internet once.

---

## Layer A — game economy, no chain (fastest)

1. Start the backend with the dev profile:
   ```bash
   SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun
   ```
   This sets `money.enforce=true`, so paid games now escrow the stake, pay the
   winner and take the rake.

2. Seed a balance. The endpoint is authenticated — grab your JWT from the app
   (it's the `Authorization: Bearer …` on any API call in the network tab) and:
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
   The response echoes the new `availableUsd` / `pendingUsd`. Seed two accounts,
   then play a paid game and watch the ledger move on the Balance tab.

`/dev/wallet/credit` writes a normal `ADJUSTMENT` ledger row — seeded funds
behave exactly like earned ones.

---

## Layer B — full on-chain deposit / withdraw

1. **Start Anvil** (and the datastores):
   ```bash
   docker compose up -d anvil postgres redis
   ```

2. **Deploy the mock tokens** (once, on a fresh Anvil):
   ```bash
   ./scripts/local-crypto/setup.sh
   ```
   On a fresh chain the two contracts land at the deterministic addresses already
   baked into `application-dev.yml` (`0x5FbD…aa3` USDC, `0xe7f1…512` USDT), so no
   env wiring is needed. If Anvil wasn't fresh, `setup.sh` prints the
   `ETH_USDC_CONTRACT` / `ETH_USDT_CONTRACT` overrides to export.

3. **Start the backend** with the dev profile:
   ```bash
   SPRING_PROFILES_ACTIVE=dev ./gradlew bootRun
   ```
   Now `crypto.networks.eth.enabled=true`, pointed at `http://localhost:8545`.

4. **Get your deposit address**: open the app, Wallet → Deposit → copy the ETH
   address. (It derives at `m/44'/60'/0'/0/{yourUserId}` from Anvil's mnemonic,
   i.e. it *is* Anvil account #yourUserId.)

5. **Simulate a deposit**:
   ```bash
   ./scripts/local-crypto/fund.sh <deposit-address> 250 usdc
   ```
   The deposit monitor polls every 5s and credits after 1 confirmation
   (Anvil mines every 2s). The balance appears on the Balance tab as a
   `CRYPTO_DEPOSIT`.

6. **Withdraw**: use the Wallet withdraw form. Dev config auto-approves (no admin
   step), and the hot wallet (Anvil account #0, funded with 10000 ETH for gas)
   signs and sends the transfer on-chain.

---

## Running the backend inside the compose network

If you run `pc2e` as a container rather than via `./gradlew bootRun`, point it at
Anvil by service name and enable the dev profile:

```yaml
# docker-compose.override.yml → pc2e.environment
- SPRING_PROFILES_ACTIVE=dev
- ETH_RPC_URL=http://anvil:8545
```

---

## Reset

```bash
docker compose rm -sf anvil && docker compose up -d anvil
./scripts/local-crypto/setup.sh
```
A fresh Anvil restores the deterministic token addresses. (Ledger balances live
in Postgres — drop/re-migrate that separately if you want a clean slate there.)

---

## Caveats

- The on-chain **withdrawal sender and sweeper are still testnet-unverified** in
  this project — this sandbox is also the first real exercise of that code, not
  just a config flip. Deposit detection is the simpler, better-trodden path.
- **ETH only.** TRON has no easy local node; test it against TronGrid Nile/Shasta
  separately if needed.
- Mock tokens are fixed at **6 decimals** to match the config — don't change one
  without the other.
- Deterministic token addresses require deploying onto a **fresh** Anvil before
  any other transaction from account #0.
