# Test-money site Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** test.playinchess.com runs on testnet money with its own database beside the real site, and no database that has seen testnet money can be booted as mainnet.

**Architecture:** Back (`playchess2earn-back`, branch `main`): a `crypto.network-mode` setting validated at boot against the chain settings and a one-row marker table. A public `GET /crypto/network` endpoint. A second compose project `pc2e-test` on the stand. Front (`playchess2earn-front`, branch `master`): a `test` config target baked into a second web image, plus a ribbon driven by `/crypto/network`.

**Tech Stack:** Kotlin/Spring Boot, Flyway SQL migrations, JUnit; Flutter 3.44.2 / Riverpod 3 / slang; docker compose, nginx, certbot on the GCP VM `pc2e-stand`.

**Spec:** `docs/superpowers/specs/2026-11-25-test-money-site-design.md` (back repo)

**Tickets:** EG-851 back guard (Tasks 1–3), EG-852 front (Tasks 6–7), EG-853 stand (Tasks 4, 8), EG-854 walk (Task 9), EG-855 runbook + .env (Tasks 5, 10).

## Global Constraints

- Mode values are exactly `TESTNET` and `MAINNET`; the endpoint also answers `OFF` when no crypto network is enabled.
- MAINNET means: `ETH_CHAIN_ID == 1`, TRON API host `api.trongrid.io`, `MONEY_TEST_CREDITS_ENABLED=false`.
- TESTNET means: `ETH_CHAIN_ID != 1`, TRON API host not `api.trongrid.io`.
- Crypto disabled on both networks: no mode required, no marker written — the live stand boots unchanged.
- Front: one English sentence per commit subject, `(EG-NNN)`, RED `test(...)` commit immediately before its `feat/fix`; no `Co-Authored-By`; stage by explicit path; `dart format` gate; dart-style skill before the first `.dart` edit.
- Back: `JAVA_HOME=openjdk@21` before `./gradlew`; full suite before push.
- Push order: front first, then back. Stand deploys only with moykin's go-ahead.
- Test site keys are throwaway testnet keys; nothing real-money is switched on.

## Review Focus

1. **The E2E stack enables ETH on Anvil (chain 31337)** (`scripts/e2e-stack.sh:324`). Without `CRYPTO_NETWORK_MODE=TESTNET` there, every E2E boot fails. Task 2 adds the variable to `e2e-stack.sh` and the compose pass-through.
2. **Integration tests that enable crypto networks** would hit the boot guard. Task 2 runs the whole back suite, not only the new tests.
3. **The marker survives a wiped `.env`.** Booting with the mode unset while crypto is on must fail, not silently write a new marker. Test in Task 2.
4. **Old front, new back (and the reverse).** The ribbon provider treats 404 or a network error as `OFF`, so the real site shows no ribbon. Test in Task 7.
5. **The test front nginx must reach the test backend, not the real one.** Its `pc2e` upstream must resolve inside the `pc2e-test` network. Check in Task 8, step 5.

---

### Task 1: Network mode setting and the pure consistency check (back)

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoNetworkMode.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoProperties.kt` (add `val networkMode: CryptoNetworkMode? = null`)
- Modify: `src/main/resources/application.yml` (`crypto.network-mode: ${CRYPTO_NETWORK_MODE:}`)
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoNetworkModeCheckTest.kt`

**Interfaces:**
- Produces: `enum class CryptoNetworkMode { TESTNET, MAINNET }`
- Produces: `object CryptoNetworkModeCheck { fun violations(crypto: CryptoProperties, testCreditsEnabled: Boolean): List<String> }` returns an empty list when consistent. It also returns empty when neither network is enabled, whatever the mode.
- Produces: `fun CryptoProperties.anyNetworkEnabled(): Boolean`

- [ ] **Step 1: Write the failing tests.** One test per rule, each asserting that `violations(...)` contains a message naming the offending setting:
  - `crypto on, mode unset → "CRYPTO_NETWORK_MODE"`
  - `MAINNET + chainId 11155111 → "ETH_CHAIN_ID"`
  - `MAINNET + TRX api https://nile.trongrid.io → "TRX_API_URL"`
  - `MAINNET + test credits → "MONEY_TEST_CREDITS_ENABLED"`
  - `TESTNET + chainId 1 → "ETH_CHAIN_ID"`
  - `TESTNET + TRX https://api.trongrid.io → "TRX_API_URL"`
  - `both networks off + mode unset → empty`
  - `TESTNET + Sepolia 11155111 + Nile + test credits → empty`
  - `MAINNET + 1 + api.trongrid.io, no credits → empty`

  A network's rules apply only when that network is enabled.
- [ ] **Step 2:** `./gradlew test --tests '*CryptoNetworkModeCheckTest*'` → FAIL, the symbol is unresolved.
- [ ] **Step 3:** Implement. Compare the TRON host with `URI(apiUrl).host`.
- [ ] **Step 4:** Rerun the tests → PASS.
- [ ] **Step 5:** Commit the RED test first, then the implementation, both `(EG-851)`.

### Task 2: Boot guard and the database marker (back)

**Files:**
- Create: `src/main/resources/db/migration/V172__crypto_network_marker.sql`. The table is `crypto_network_marker(id smallint primary key check (id = 1), mode varchar(16) not null, first_seen_at timestamptz not null default now())`. Renumber if V172 is taken at execution time.
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoNetworkModeGuard.kt`
- Modify: `scripts/e2e-stack.sh` (add `CRYPTO_NETWORK_MODE=TESTNET` beside `ETH_CHAIN_ID=31337`), `docker-compose.yml` (pass `CRYPTO_NETWORK_MODE` through beside `CRYPTO_ETH_ENABLED`), `deploy/gcp-stand/env.gcp.example` (document it)
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoNetworkModeGuardTest.kt` (integration, Postgres as the other `*IntegrationTest`s use)

**Interfaces:**
- Consumes: `CryptoNetworkModeCheck.violations`, `CryptoProperties.anyNetworkEnabled()`, `MoneyProperties.testCreditsEnabled`
- Produces: a `@Component class CryptoNetworkModeGuard(jdbc: JdbcTemplate, crypto: CryptoProperties, money: MoneyProperties)` with `fun verify()`. It runs at `ApplicationStartedEvent` and throws `IllegalStateException`, which aborts the boot.

- [ ] **Step 1: Write the failing tests.**
  - `crypto off → verify() passes, marker table stays empty`
  - `TESTNET on empty marker → row written with TESTNET`
  - `TESTNET with marker TESTNET → passes`
  - `MAINNET with marker TESTNET → throws, message contains "TESTNET" and "MAINNET"`
  - `violations present → throws, lists them, writes no marker`
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement. Insert with `on conflict (id) do nothing`, then read it back and compare.
- [ ] **Step 4:** Run the new tests → PASS. Then run the **full suite**: `export JAVA_HOME=$(brew --prefix openjdk@21) && ./gradlew test` → green. Any test that enables a network gets `crypto.network-mode=TESTNET` in its properties.
- [ ] **Step 5:** Commit the RED test, then the implementation `(EG-851)`.

### Task 3: Public network mode endpoint (back)

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoWalletController.kt` (or a small `CryptoNetworkController.kt` in the same package)
- Modify: `src/main/kotlin/com/playchess2earn/chess/shared/security/WebSecurityConfig.kt` (`authorize("/crypto/network", permitAll)`)
- Test: `CryptoNetworkControllerTest.kt`; add a row in `WebSecurityConfigTest.kt`

**Interfaces:**
- Produces: `GET /crypto/network` → `200 {"mode":"TESTNET"|"MAINNET"|"OFF"}`, no auth.

- [ ] **Step 1:** Tests: each of the three answers. An anonymous request gets 200.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit the RED test, then the implementation `(EG-851)`.

### Task 4: Test-site compose project and deploy flag (back)

**Files:**
- Create: `docker-compose.test-site.yml`. It layers on `docker-compose.yml` and keeps only `pc2e` (one replica), `postgres`, `redis`, Artemis if the STOMP relay requires it (else the simple broker), and a `web` service. `web` builds the front image with `CONFIG_TARGET=test` from `WEB_CHECKOUT`. Volumes are named, there are no host ports except the two loopback ports nginx proxies to (API 127.0.0.1:18080, web 127.0.0.1:18000), and LiveKit, egress, gorush and monitoring are off.
- Create: `deploy/gcp-stand/env.test.example`. It holds every key the test site needs: `CRYPTO_NETWORK_MODE=TESTNET`, `CRYPTO_ETH_ENABLED=true`, `ETH_CHAIN_ID=11155111`, `ETH_RPC_URL=https://ethereum-sepolia-rpc.publicnode.com`, `ETH_USDC_CONTRACT=0x1c7D4B196Cb0C7B01d743Fbc6116a902379C7238`, `CRYPTO_TRX_ENABLED=true`, `TRX_API_URL=https://nile.trongrid.io`, `TRX_USDT_CONTRACT=TXYZopYRdj2D9XRtbG411XZZ3kM5VkAeBf`, `MONEY_ENFORCE=true`, `MONEY_TEST_CREDITS_ENABLED=true`, `TOURNAMENT_PAID=true`, `PUZZLE_PAID_MODES=true`, `API_DOMAIN=test-api.playinchess.com`, and the key/mnemonic placeholders. Verify each contract on the explorer before use. Tokens without a testnet contract are disabled, by blanking them if the code allows; otherwise note it.
- Modify: `scripts/deploy.sh`. The new `--test` option runs the same steps under project `pc2e-test` with `--env-file .env.test` and `COMPOSE_FILE=docker-compose.yml:docker-compose.test-site.yml`, with no canary and no maintenance wall.
- Modify: `deploy/gcp-stand/nginx.conf`. Add vhosts `test.playinchess.com` → 127.0.0.1:18000 and `test-api.playinchess.com` → 127.0.0.1:18080 (WebSocket upgrade as on api.*), both with `add_header X-Robots-Tag "noindex, nofollow" always`.

- [ ] **Step 1:** `docker compose -p pc2e-test --env-file deploy/gcp-stand/env.test.example -f docker-compose.yml -f docker-compose.test-site.yml config` → exits 0. Its output contains no `8080:` host port and no `livekit` service.
- [ ] **Step 2:** `scripts/deploy.sh --test --dry-run` → prints the pc2e-test steps and runs nothing.
- [ ] **Step 3:** Commit `feat(deploy): ... (EG-853)`.

### Task 5: Money setup runbook (back)

**Files:**
- Create: `docs/money-setup.md`

Content:
- A table: every money/crypto/KYC/geo setting from `application.yml` lines 140–440, its default, its test-site value and its real-site value.
- The switch-on runbook for real money. It links `docs/money-enforcement.md`, EG-698 and EG-699, and ends with the Go/No-go list: legal answers Q1–Q3, KMS signer, backups, geo lists set, sanctions screening EG-856, KYC on deposits EG-857.
- Why the two sites never share a database (one paragraph, from the spec).

- [ ] **Step 1:** Write it. **Step 2:** Every env var it names exists in `application.yml` or a compose file: `grep -c` each one. **Step 3:** Commit `docs(money): ... (EG-855)`.

### Task 6: Front `test` config target (front)

**Files:**
- Modify: `tool/gen_config.dart`. Add a `test` target with the prod map's keys, but `baseUrl`/`webSocketUrl`/`googleAuthUrl` on `https://test-api.playinchess.com` and `callbackUrlScheme` `https://test.playinchess.com/auth`. It still passes `--FLAVOR=prod`, so the tracked `lib/app_config.dart` (whose `Flavor` enum is dev/prod) does not change. `liveKitUrl` stays prod.
- Modify: `Dockerfile` (`ARG CONFIG_TARGET=prod` before line 32; `dart run tool/gen_config.dart ${CONFIG_TARGET}`)
- Test: `test/tool/gen_config_test.dart` (if `tool/` code is untestable as is, extract the maps into `tool/config_targets.dart` and test that)

- [ ] **Step 1:** Test: the `test` target's `baseUrl` is `https://test-api.playinchess.com`, its key set equals prod's, and its flavor is `prod`. **Step 2:** FAIL. **Step 3:** Implement. **Step 4:** PASS. Run `git checkout -- lib/app_config.dart` after any manual gen_config run.
- [ ] **Step 5:** Commit the RED test, then the implementation `(EG-852)`.

### Task 7: Test-money ribbon (front)

**Files:**
- Create: `lib/src/features/wallet/domain/network_mode.dart` (`enum WalletNetworkMode { testnet, mainnet, off }`)
- Create: `lib/src/features/wallet/data/network_mode_datasource.dart` (`GET /crypto/network` on the plain `dioProvider`, since the endpoint is public)
- Create: `lib/src/features/wallet/application/network_mode_provider.dart` (`@riverpod Future<WalletNetworkMode> walletNetworkMode(Ref ref)`). Any error or a 404 maps to `off`; it is fetched once per session (keepAlive).
- Create: `lib/src/features/wallet/presentation/widgets/test_money_ribbon.dart`. A full-width strip at the top of the shell when the mode is `testnet`, else `SizedBox.shrink()`. Text via slang: `"Test site — test money. Nothing here is real."`. Style from an `AppText` token. Key in `core/e2e_keys.dart`.
- Modify: `lib/src/features/wallet/integration/widgets.dart` (export the ribbon), the shell scaffold in `lib/src/app/` (place it above the app bar), and `lib/src/features/wallet/i18n/*_en.i18n.json` (then `dart run slang`)
- Modify: the deposit network list. When the mode is `testnet`, the network names read "Ethereum Sepolia (test)" and "TRON Nile (test)".
- Test: `test/features/wallet/application/network_mode_provider_test.dart`, `test/features/wallet/presentation/widgets/test_money_ribbon_test.dart`

- [ ] **Step 1: Write the failing tests:**
  - provider: `{"mode":"TESTNET"} → testnet`, `"MAINNET" → mainnet`, `404 → off`, `network error → off`. The fake fails persistently (Riverpod 3 retries).
  - ribbon: testnet → the text is found and its `getSize` height > 0; mainnet → not found; off → not found.
- [ ] **Step 2:** FAIL. **Step 3:** Implement. **Step 4:** `flutter test test/features/wallet` → PASS. `flutter analyze` is clean, the format gate passes, and `tool/check_feature_boundaries.sh` is clean.
- [ ] **Step 5:** Commit the RED test, then the implementation `(EG-852)`.

### Task 8: Bring the test site up on the stand (ops)

Prerequisites from moykin:
- Cloudflare A records `test` and `test-api` → 34.7.212.153. DNS only (grey cloud) until the certificates are issued.
- Google Cloud Console: an authorized redirect URI `https://test-api.playinchess.com/login/oauth2/code/google` and the JS origin `https://test.playinchess.com`.

- [ ] **Step 1:** Both checkouts on the stand are at the pushed commits (`/opt/pc2e/playchess2earn-{back,front}`).
- [ ] **Step 2:** Generate a fresh BIP-39 mnemonic and fresh ETH/TRX hot-wallet keys on the stand itself. Write them into `/opt/pc2e/playchess2earn-back/.env.test` (mode 600) from `env.test.example`. Print only the hot-wallet addresses, never a key.
- [ ] **Step 3:** `sudo certbot --nginx -d test.playinchess.com -d test-api.playinchess.com`. Install the two vhosts, back up the old config to `/root/nginx-bak-<date>-eg853`, run `nginx -t`, then reload.
- [ ] **Step 4:** `scripts/deploy.sh --test` → the backend is ready. `curl -s https://test-api.playinchess.com/crypto/network` → `{"mode":"TESTNET"}`. `curl -sI https://test.playinchess.com | grep -i x-robots-tag` → noindex.
- [ ] **Step 5:** Check that the test web container's `pc2e` resolves to the test backend: `docker exec <test web> getent hosts pc2e` shows an IP on the `pc2e-test` network.
- [ ] **Step 6:** In a browser, the ribbon shows on test.playinchess.com and not on playinchess.com.
- [ ] **Step 7:** Give moykin the two hot-wallet addresses plus the user's deposit addresses for the faucets: Google Cloud Web3 faucet (Sepolia ETH), faucet.circle.com (Sepolia USDC), nileex.io (Nile TRX + USDT).

### Task 9: Walk the money path (EG-854)

Two accounts, A and B, on the test site. Record each step's result in EG-854. Every defect becomes its own ticket.

- [ ] Deposit: Sepolia USDC to A, Nile USDT to B. Each balance is credited after the configured confirmations.
- [ ] A staked game A vs B: the stake is escrowed, then the settlement pays winner = 2×stake − 5% rake.
- [ ] A money tournament (EG-725): entry, arena, prize settlement.
- [ ] A loss limit set on A fires (EG-246 / EG-659).
- [ ] Withdrawal by B: KYC_REQUIRED first, KYC approved in /admin/kyc, then the code, manual approval and an on-chain tx visible in the explorer.
- [ ] Reconciliation: `totalCustodyUsd` matches the on-chain float.
- [ ] Admin test credits work on the test site. On the real site the endpoint is absent.

### Task 10: Real-site `.env` cleanup (EG-855)

- [ ] Back up `/opt/pc2e/playchess2earn-back/.env` to `.env.bak-<date>-eg855`.
- [ ] Remove the duplicate `MONEY_ENFORCE`. Keep the value the running containers actually see (`docker exec playchess2earn-back-pc2e-1 printenv MONEY_ENFORCE`), and tell moykin which one that was.
- [ ] Nothing else in that `.env` changes.
