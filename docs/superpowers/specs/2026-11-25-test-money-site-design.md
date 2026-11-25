# Test-money site beside the real one — design

Date: 2026-11-25. Owner: moykin.

## Why

moykin wants to switch real money on, safely, and until launch keep being able
to play with test money. Doing both on one site is unsafe today: deposit
addresses, the chain monitors' block cursors and the single `USD` ledger carry no
"test/real" mark, so flipping the stand from testnet to mainnet would turn test
dollars (admin test credits, testnet deposits) into withdrawable USDT and point
the mainnet monitor at a testnet block height.

## Decision (moykin, 2026-11-25): two sites

| | test site | real site |
|---|---|---|
| Web | `test.playinchess.com` | `playinchess.com` (unchanged) |
| API | `test-api.playinchess.com` | `api.playinchess.com` |
| Database | its own Postgres (own compose project) | the existing one |
| Chains | Ethereum Sepolia, TRON Nile | Ethereum mainnet, TRON mainnet — **off until moykin decides, after the legal pass** |
| Admin test credits | on | always off |
| Keys | throwaway testnet mnemonic + hot keys | fresh mainnet secrets, never on disk in plaintext (EG-698) |
| Indexing | `X-Robots-Tag: noindex`, robots disallow | indexed |

"Switching" between test and real money = opening the other address. The two
never share a row, a key or a block cursor.

Approaches considered: (1) two sites — picked; near-zero code, physical
isolation. (2) a `MONEY_REALM` mark on every balance/ledger/crypto row in one
database — same accounts for both, but touches ~10 ledger queries, 6–7 crypto
tables and migrations in the money core: days of work and risk exactly where a
bug costs money. (3) testnet now, wipe before real money — no way back to test.

## Parts

### 1. Back: a network mode the database remembers (code, TDD)
- New required setting `CRYPTO_NETWORK_MODE=TESTNET|MAINNET` when any crypto
  network is enabled.
- Boot refuses to start when the settings contradict the mode:
  MAINNET with `MONEY_TEST_CREDITS_ENABLED=true`, `ETH_CHAIN_ID != 1` or a non-mainnet
  TRON API URL; TESTNET with `ETH_CHAIN_ID == 1` or the mainnet TronGrid URL.
- The first boot with crypto on writes the mode into the database; a later boot
  with the other mode refuses to start. A database that has seen testnet money
  can never be switched to mainnet by an `.env` edit.
- The public config the client already reads gains `networkMode`.

### 2. Front: a second web image for the test host
- `tool/gen_config.dart test` bakes the test API URLs; the Dockerfile takes
  `CONFIG_TARGET`. (Changed from "one build picks the API by host" after the
  plan's recon: `AppConfig.baseurl` & co. are read as consts in 71 places.)
- When the server says TESTNET: a permanent "Test site — test money, nothing
  here is real" ribbon, and the deposit screen names the test networks and links
  the faucets.
- Test host pages carry `noindex`; the sitemap and canonical stay on the prod host.

### 3. Stand infra
- Cloudflare DNS `test` and `test-api` → stand IP (moykin, Cloudflare is theirs).
- certbot certificates, nginx vhosts with `X-Robots-Tag: noindex`.
- A second compose project `pc2e-test` from the same checkout and commit, env file
  `.env.test` (mode 600): one replica, own Postgres/Redis volumes, no LiveKit
  recording, no monitoring duplicate. `scripts/deploy.sh --test` deploys it.
- Testnet config: Sepolia public RPC + Circle test USDC; Nile TronGrid + Nile
  test USDT; tokens without a testnet contract switched off.
- Google sign-in: add the test API redirect URI in Google Cloud console (moykin).
- Backups of the test DB: not needed.

### 4. The money path, walked end to end on the test site
Two accounts; faucet funds (moykin taps the faucets — they need a human):
deposit Sepolia USDC and Nile USDT → balance → staked game → settlement and
rake → KYC approval → withdrawal (code, manual approval, on-chain send) →
reconciliation against the chain → money tournament (EG-725) → loss limit fires
(EG-246/EG-659). Every defect found becomes its own ticket.

### 5. Real site readiness (prepared, NOT switched on)
- EG-698: mnemonic and hot keys out of `.env` (GCP Secret Manager / KMS signer).
- EG-699: nightly off-host backups + restore rehearsal.
- `.env` cleanup: the duplicate `MONEY_ENFORCE`, test credits off.
- `docs/money-setup.md`: every money setting, its test and real value, and the
  switch-on runbook (with money-enforcement.md's "nothing escrowed" rule).
- Real money is switched on only by moykin, after the legal pass.

### 6. Legal research draft
A self-serve analysis (no lawyer budget): skill-vs-chance, a player-country map
that becomes `GEO_ALLOWED/FREE_PLAY_ONLY/BLOCKED`, operator jurisdictions,
crypto/AML, GDPR, ToS, and the short list of questions for one paid consultation.

## Non-goals
- Switching real money on.
- Card/fiat deposits.
- Sharing accounts between the two sites.

## Left to the builder
- How lean the test compose can be (Artemis/ZooKeeper/Traefik vs single node).
- LiveKit on the test site: off, or shared with a room-name prefix.
- Which testnet token contracts exist; disable the rest.
