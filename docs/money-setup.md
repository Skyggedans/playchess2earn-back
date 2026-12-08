# Money setup: the test site, the real site, and switching real money on

Owner: moykin. Written 2026-11-26 with EG-851..EG-855.

## Two sites, never one database

| | test site | real site |
|---|---|---|
| Web / API | `test.playinchess.com` / `test-api.playinchess.com` | `playinchess.com` / `api.playinchess.com` |
| Compose | project `pc2e-test`, `docker-compose.test-site.yml`, `.env.test`, `secrets-test/` | `playchess2earn-back`, `COMPOSE_FILE` in `.env` |
| Deploy | `scripts/deploy.sh --test` (and CI `deploy-test-site` after every green push) | `scripts/deploy.sh` (CI `deploy-stand`) |
| Chains | Ethereum Sepolia, TRON Nile, `CRYPTO_NETWORK_MODE=TESTNET` | off; MAINNET only once moykin switches real money on |
| Money | everything on, admin test credits on | `MONEY_ENFORCE` as `.env` says; test credits always off |

Switching between test money and real money means opening the other address.
The two never share a row, a key or a block cursor.

Why: deposit addresses, the chain monitors' block cursors and the single `USD`
ledger carry no test/real mark. Flipping one database from testnet to mainnet
would turn test dollars (admin credits, testnet deposits) into withdrawable
USDT, and would start the mainnet monitor at a testnet block height. So the
database carries the mark instead. The first boot with a network on writes
`TESTNET` or `MAINNET` into `crypto_network_marker`
(`CryptoNetworkModeGuard`). Every later boot that names the other mode, or
none, refuses to start. Getting from testnet to mainnet takes a new database,
never an `.env` edit.

`GET /crypto/network` answers `{"mode":"TESTNET"|"MAINNET"|"OFF"}` to anyone.
The client shows its "Test site — test money" ribbon on `TESTNET`.

## Boot refuses a contradiction

`CryptoNetworkModeCheck`, at boot, while either network is enabled:

- `CRYPTO_NETWORK_MODE` is unset → refused.
- `MAINNET` with `ETH_CHAIN_ID` ≠ 1, with a `TRX_API_URL` host other than
  `api.trongrid.io`, or with `MONEY_TEST_CREDITS_ENABLED=true` → refused.
- `TESTNET` with `ETH_CHAIN_ID` = 1, or with `TRX_API_URL` on
  `api.trongrid.io` → refused.
- A disabled network's settings are not judged. With both networks off,
  nothing is asked, and the real site boots as it always has.

## Every money setting

The default is `application.yml`'s. "Test" is `deploy/gcp-stand/env.test.example`.
"Real at launch" is the value to set when real money goes on. A dash means
leave the default.

### Ledger and paid features

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `MONEY_ENFORCE` | false | true | true, switched by [money-enforcement.md](money-enforcement.md) only |
| `MONEY_TEST_CREDITS_ENABLED` | false | true | **false** (boot refuses true on MAINNET) |
| `MONEY_CANCEL_PENALTY` | 1.00 | – | – |
| `MONEY_SETTLEMENT_RAKE` | 0.05 | – | – |
| `TOURNAMENT_PAID` | false | true | true |
| `PUZZLE_PAID_MODES` | false | true | true |
| `SPONSOR_ENFORCE` | false | true | true |
| `GAME_LIMITS_ENABLED` / `GAME_MAX_STAKED_ROUNDS` | true / 20 | – | – |
| `LOBBY_LIMITS_ENABLED` / `LOBBY_MAX_PAIR_CHALLENGES` | true / 10 | – | – |
| `ANTICHEAT_ENABLED` | true | – | true. Off releases every payout hold |

### Responsible play

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `RESPONSIBLE_ENFORCE` | true | – | true |
| `RESPONSIBLE_RAISE_DELAY_HOURS` | 24 | – | – |
| `RESPONSIBLE_REOPEN_DELAY_HOURS` | 24 | – | – |
| `RESPONSIBLE_PULSE_MAX_WINDOW_HOURS` | 24 | – | – |

Loss limits bite only while `MONEY_ENFORCE` is on (EG-246, EG-659). The test
site is where that gets walked.

### Identity (KYC)

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `KYC_ALLOWANCE_ENFORCE` | true | – | true |
| `KYC_ALLOWANCE_LIFETIME_USD` | 0.00 | – | 0.00, so the first withdrawal needs KYC (EG-843) |
| `KYC_DOCUMENT_PEPPER` | (none) | its own | its own, set once, never changed |
| `S3_PRIVATE_BUCKET` | `playinchess-private-files` | `pc2e-test-private-files` | `playinchess-private-files`, in the self-hosted MinIO beside the recordings (EG-885) |
| `KYC_APPROVED_RETENTION` / `KYC_REJECTED_RETENTION` | P30D / P7D | – | after the legal pass (GDPR) |

KYC on deposits above €2,000 and the 18+ confirmation are EG-857. They are not
built yet.

### Chains

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `CRYPTO_NETWORK_MODE` | (none) | TESTNET | MAINNET |
| `CRYPTO_MASTER_MNEMONIC` | (none) | file in `secrets-test/` | a fresh phrase, from Secret Manager / KMS (EG-698), never in `.env` |
| `CRYPTO_ETH_ENABLED` | false | true | true |
| `ETH_CHAIN_ID` | 1 | 11155111 | 1 |
| `ETH_RPC_URL` | (none) | ethereum-sepolia-rpc.publicnode.com | a paid endpoint (Infura / Alchemy) that serves `eth_getLogs` over 500 blocks |
| `ETH_VERIFY_RPC_URL` | (none) | – | **required**: another operator than `ETH_RPC_URL`, e.g. eth.drpc.org; every deposit is re-read there before it is credited (EG-860) |
| `ETH_CONFIRMATIONS` | 12 | 3 | 12 |
| `ETH_HOT_WALLET_ADDRESS` / `_PRIVATE_KEY` | (none) | fresh, file in `secrets-test/` | fresh, the key from KMS (EG-698) |
| `ETH_USDC_CONTRACT` | mainnet USDC | 0x1c7D…7238 (Circle Sepolia) | the default |
| `ETH_USDT_CONTRACT` | mainnet USDT | blank (no Sepolia USDT) | the default |
| `ETH_HOT_WALLET_MIN_NATIVE` | 0.05 | – | – |
| `ETH_EXPLORER_TX_URL` | etherscan.io | sepolia.etherscan.io | the default |
| `CRYPTO_TRX_ENABLED` | false | true | true |
| `TRX_API_URL` | api.trongrid.io | nile.trongrid.io | the default |
| `TRX_API_KEY` | (none) | – | a TronGrid key (the free rate limit bites) |
| `TRX_VERIFY_API_URL` | (none) | – | **required**: a TRON node with the solidity API, not TronGrid, e.g. tron-rpc.publicnode.com (EG-860) |
| `TRX_CONFIRMATIONS` | 20 | 5 | 20 |
| `TRX_HOT_WALLET_ADDRESS` / `_PRIVATE_KEY` | (none) | fresh, file in `secrets-test/` | fresh, the key from KMS |
| `TRX_USDT_CONTRACT` | mainnet USDT | TXYZ…eBf (Nile) | the default |
| `TRX_USDC_CONTRACT` | mainnet USDC | blank | the default |
| `TRX_EXPLORER_TX_URL` | tronscan.org | nile.tronscan.org | the default |
| `*_SWEEP_THRESHOLD_USD` / `*_MIN_DEPOSIT_USD` | 10.00 | – | – |

A blank token contract switches that token off without an error.

### Withdrawals

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `CRYPTO_WITHDRAWAL_ENABLED` | true | – | true |
| `CRYPTO_WITHDRAWAL_AUTO_APPROVE_USD` | 0 | 0 | **0**: every withdrawal reviewed by hand at first |
| `CRYPTO_WITHDRAWAL_MANUAL_CEILING_USD` | 10000.00 | – | – |
| `CRYPTO_WITHDRAWAL_DAILY_LIMIT_USD` | 1000.00 | – | – |
| `CRYPTO_WITHDRAWAL_FEE_USD` / `_MIN_USD` | 1.00 / 5.00 | – | – |
| `CRYPTO_WITHDRAWAL_CONFIRMATION_ENABLED` | true | – | true |
| `CRYPTO_AUTO_WITHDRAWAL_ENABLED` | true | – | false until manual review has a track record |

### Where a player may play

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `GEO_ENABLED` | false | false | true, with the `geo` profile and a MaxMind account (`MAXMIND_ACCOUNT_ID` / `MAXMIND_LICENSE_KEY`) |
| `GEO_ON_FAILURE` | ALLOWED | – | after the legal pass: BLOCKED is the cautious choice |
| `GEO_ALLOWED` / `GEO_FREE_PLAY_ONLY` / `GEO_BLOCKED` | (none) | – | from the legal analysis (proposed: `GEO_ALLOWED=PL,DE,AT,NL,MT,IL`) |

### Accounts

| Setting | Default | Test | Real at launch |
|---|---|---|---|
| `EMAIL_CONFIRMATION_REQUIRED` | true | false | **true** (the stand has it false today) |
| `WALLET_AUTH_ENABLED` | true | false | – |

## Switching real money on (the runbook)

Nothing here is done by an agent. moykin decides, after the legal pass.

**Go / No-go.** Every line must be yes:

1. The legal analysis' consultation questions Q1–Q3 are answered: skill versus
   chance for P2P stakes, the operator's jurisdiction and licence, and MiCA/CASP
   for custody.
2. The master mnemonic and hot keys come from Secret Manager / a KMS signer,
   with nothing in `.env` (EG-698).
3. Nightly off-host backups run and a restore has been rehearsed (EG-699). The
   `pc2e-backup` timer is installed on the host.
4. The GCP project is on paid billing. A trial project's VM is deleted on day
   91, and the database with it.
5. `GEO_*` lists are set from the legal analysis, and GeoIP is live.
6. Sanctions screening of deposits and payout addresses works (EG-856).
7. KYC on cumulative deposits and the 18+ confirmation work (EG-857).
8. The test site has walked the whole money path green (EG-854).
9. The real database has no chain history: `crypto_sync_state`,
   `crypto_addresses`, `crypto_deposits`, `crypto_deposit_intents` and
   `crypto_withdrawals` are empty. Boot refuses a first MAINNET mark otherwise
   (`CryptoNetworkModeGuard`): whose chain those rows came from cannot be told,
   so such a database starts real money only after it is replaced.

**Steps:**

1. Raise the maintenance wall. Confirm that nothing is escrowed, as
   [money-enforcement.md](money-enforcement.md) requires.
2. Back up `.env`: `cp .env .env.bak-$(date +%F)-real-money`.
3. Fresh secrets: a new mnemonic and new hot-wallet keys, generated offline and
   stored in the KMS, never reused from the test site.
4. In `.env`, set the "Real at launch" column above. In particular:
   `CRYPTO_NETWORK_MODE=MAINNET`, `MONEY_TEST_CREDITS_ENABLED=false`, and
   `EMAIL_CONFIRMATION_REQUIRED=true`. Set paid RPC endpoints.
5. Test balances: the real database must hold none. Admin test credits were
   on there before (the stand flag table, 2026-11-25). Zero every
   `user_balances` row and record the reason in the ledger. Check go/no-go 9
   in the same sitting. This is the one step to do with a second pair of eyes.
6. `scripts/deploy.sh --maintenance`. The first boot writes `MAINNET` into
   `crypto_network_marker`, and from then on this database can only be
   mainnet.
7. Check `curl https://api.playinchess.com/crypto/network` → `MAINNET`, and that
   the deposit screen lists only mainnet networks.
8. Lower the wall. Watch the first deposits and withdrawals by hand.

## Bringing the test site up (once)

1. Cloudflare: `test` and `test-api` A records → the stand, grey cloud
   (moykin).
2. Google Cloud console, the web OAuth client: redirect URI
   `https://test-api.playinchess.com/login/oauth2/code/google`, JS origin
   `https://test.playinchess.com` (moykin).
3. Buckets `pc2e-test-public-files` and `pc2e-test-private-files` on a MinIO
   the test site may write (`S3_*` in `.env.test`); pc2e creates them at
   start-up when the keys allow it (EG-885, EG-888).
4. Fill `.env.test` from `deploy/gcp-stand/env.test.example` (mode 660, group
   pc2e). Put the keys in `secrets-test/`, generated on the stand and never
   printed.
5. Install `deploy/gcp-stand/nginx-test-site.conf`, then
   `certbot --nginx -d test.playinchess.com -d test-api.playinchess.com`.
6. `scripts/deploy.sh --test`.
7. Fund the hot wallets and test accounts from the faucets: Google Cloud Web3
   faucet (Sepolia ETH), faucet.circle.com (Sepolia USDC), nileex.io (Nile TRX
   and USDT).

What the test site cannot do: Full games (camera required), because it has no
SFU of its own. Push notifications and wallet sign-in are off too.
