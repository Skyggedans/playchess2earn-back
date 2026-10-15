# Withdrawal + KYC — closing the design gaps

**Date:** 2026-10-15
**Repos:** `playchess2earn-back` (domain, API, migration, E2E stack and seed), `playchess2earn` (wallet and KYC UI, Patrol E2E)
**Source:** the `withdraw` progress report (artifact 43fb631c, 73 %), checked against
`design/wd-screens.jsx`, `wd-status.jsx`, `wd-kyc.jsx` and the code at front `fe279781` / back `7a96645`.

## Context

The withdrawal flow works end to end. ETH and TRX payouts are signed and broadcast for real. A KYC
flow exists, a confirmation step with an e-mailed code exists, and so does a lifetime allowance without
KYC. Against the mockups, though, the flow is missing whole states. It also contradicts them in places,
and in one place it breaks its own promise:

- **Cancel.** The mockup promises a free cancel while a request is queued, three times over. The app
  says "It cannot be called back" in the same place, and no cancel exists on either side. With the
  default `auto-approve-threshold-usd: 0`, every withdrawal sits in `REQUESTED` until an admin acts.
  That can be hours, and nothing is signed during that time.
- **Timeline.** The status timeline has times on two of its four steps. It has no queue position and
  no total time, because the entity records neither approval nor completion.
- **Manual review.** A manual review is one line in the timeline. The panel that explains it is
  missing, and so is any way to reach a person.
- **KYC retake.** A retake after a rejection creates a new verification row and drops the document that
  was already accepted. `canSubmit` then demands both photos again, while the page says only one needs
  retaking. This is the one place where the app tells the user something untrue.
- **Allowance.** The form learns about the no-KYC allowance only when the server refuses on "Continue".
- **Address.** The address is validated only on "Continue". The error never clears while the field is
  edited.
- **History.** History is free-form tiles. It shows server enum labels, so "Manual review" never appears
  in a row.

## Owner decisions (2026-10-15)

- **Build the cancel.** A user may cancel their own request while it is `REQUESTED` (or waiting for KYC)
  and has never been broadcast. The money returns to the available balance at once.
- **Confirmation stays an e-mailed code.** There is no TOTP authenticator and no "confirm by email
  instead" toggle. Where the mockup differs, that difference is a decision.
- **In the batch:**
  - queue position;
  - selfie by camera (`image_picker`);
  - a withdrawal that continues by itself once KYC is approved.
- **Out of the batch:** the Polygon network.
- **E2E runs on a live chain.** The E2E stack gets its own Anvil, so a withdrawal is approved, broadcast
  and completed for real.

Decided while designing, each because the alternative would say something untrue or break a standing
rule:

- **Review panel.** It never names the trigger. The hold reason is deliberately never sent, and
  `wallet_withdraw_status_test` pins that.
- **Figures.** No invented figures: no "1 in 5 first submissions", no "the longest this month took
  4 h 12 m".
- **E-mail.** No promises of e-mail ("we'll email at each step"), because none is sent.
- **Over-daily banner.** No "raise it after verification" and no Verify link. KYC does not raise the
  $1,000 daily limit.
- **Back links.** No "Back to lobby" (standing rule: no in-app back links). Done shows "View history" and
  "Close".
- **History window.** History is not cut to 30 days. Hiding money movements is worse than a long list.

## Backend

### Migration V140

There is one migration, `V140__withdrawal_cancel_and_kyc_retake.sql`:

- **`crypto_withdrawals`:**
  - The status CHECK (from V37, never widened) is widened with `CANCELLED` and `AWAITING_KYC`.
  - New nullable `TIMESTAMP` columns: `approved_at`, `completed_at`, `cancelled_at`,
    `review_started_at`.
  - Backfill: `completed_at = updated_at` for `COMPLETED` rows. Nothing updates a completed row
    afterwards.
- **`kyc_documents`:** a new nullable `file_name VARCHAR(255)`.

`FreshDatabaseMigrationTest` moves to `(1..140)`. A new migration test checks that the status CHECK
equals `CryptoWithdrawalStatus.entries` (the pattern from `BalanceTxTypeCheckMigrationTest`).

### Cancel

`POST /wallet/withdrawals/{id}/cancel` calls `CryptoWithdrawalService.cancel(userId, id)`.

The cancel follows these rules:

- **Locking.** The row is loaded under a pessimistic write lock (find → lock → refresh; a `@Lock` query
  alone reads stale, as EG-507 showed).
- **Ownership.** Not the caller's row → 404.
- **Cancellable** is `CryptoWithdrawal.isCancellable`, one rule shared by `cancel` and the DTO. All of
  these must hold:
  - the status is `REQUESTED` or `AWAITING_KYC`;
  - `approvedAt == null`, `resendCount == 0` and `txHash == null`. Only APPROVED rows are ever signed,
    and every path into APPROVED stamps `approvedAt`. A dead-after-max-resends row goes back to
    `REQUESTED` with its tx fields cleared, so the tx fields alone cannot tell; that branch now also
    increments `resendCount`;
  - `!filedByAutoWithdrawal`.

  Anything else → 409 `WITHDRAWAL_NOT_CANCELLABLE`.

  Owner decision: a row filed by the auto-withdrawal instruction or by a self-exclusion payout is never
  cancellable. The instruction is switched off in Settings, and a self-exclusion keeps draining the
  balance through its standing instruction, which a pause would stop.
- **Effect.** The status becomes `CANCELLED`, `cancelledAt` is set, and
  `moneyService.releaseWithdrawal(user, totalChargeUsd)` returns the money (pending → available, no
  ledger row, the same as a reject).
- **Every exit from `REQUESTED` takes the same lock first:** `approve`, `reject`,
  `releaseExpiredHold`, the KYC release below, and `cancel`. Today `approve` reads, checks and saves with
  no `@Version`, so an approve racing a cancel could resurrect a cancelled row whose money was already
  released.
- **Status lists.** `CANCELLED` stays out of `PENDING_STATUSES` and out of `DAILY_LIMIT_STATUSES`.
- **DTO.** `CryptoWithdrawalDto.cancellable: Boolean` is computed on the server, so the client never
  re-derives the broadcast rule.

### Timeline facts

The DTO gains `approvedAt`, `completedAt`, `cancelledAt` and `reviewStartedAt` (epoch ms, per the
no-JSR-310 rule), plus `queuePosition: Int?` and `reviewEtaHours: Int`.

- **`approvedAt`** is set wherever a row becomes `APPROVED`: create with auto-approve, admin approve,
  hold release, KYC release.
- **`completedAt`** is set in `complete`.
- **`reviewStartedAt`** is set wherever a manual hold begins, that is, `holdReason` set with no
  `autoApproveAfter`:
  - create under a hold with no delay;
  - approve refused by a live hold;
  - release stopped by a hold with no delay;
  - a dead tx past `maxResends`.
- **`queuePosition`**, for a `REQUESTED` row not under a hold, is
  `1 + count(REQUESTED, no holdReason, no autoApproveAfter, createdAt < this.createdAt)` across all
  users. For any other row it is null.
- **Ordering.** The admin list (`GET /admin/withdrawals`) and the processor's `findAllByStatus(APPROVED)`
  are ordered by `createdAt` ascending, so the number is honest.
- **`reviewEtaHours`** comes from the new property `crypto.withdrawal.review-eta-hours`, default 2.

### Network ETA and the daily reset

- `crypto.networks.<n>.withdrawal-eta-minutes` (ETH 5, TRX 2, dev 1) is exposed as
  `CryptoNetworkDto.withdrawalEtaMinutes`.
- `CryptoWithdrawalQuoteDto.dailyResetsAt` (epoch ms) is the next UTC midnight. That is exactly where
  `usedTodayUsd` starts its window.

### A withdrawal that waits for KYC

- **Request.** `CryptoWithdrawalRequestDto.awaitVerification: Boolean = false`.
- **Create.** When the only refusal is `KYC_ALLOWANCE_EXCEEDED`, the origin is human and
  `awaitVerification` is true, `create` reserves the money and saves the row as `AWAITING_KYC`. No hold
  is evaluated and nothing is auto-approved yet. A second one while one is waiting → 409
  `WITHDRAWAL_AWAITING_KYC`. Without the flag the refusal stays exactly as it is.
- **Limits.**
  - The daily limit counts `AWAITING_KYC`, because the money was filed today.
  - The lifetime no-KYC sum does not count it, so the $80 still allowed without KYC stays withdrawable
    on its own.
  - The confirmation code is required as for any human withdrawal.
- **Release.** A `@ApplicationModuleListener` on `KycDecidedEvent` in `crypto` acts only on approval. It
  runs as `REQUIRES_NEW` already, so it adds no `@Transactional` of its own. For each `AWAITING_KYC` row
  of that user, under the row lock, it applies create's rules:
  - `PayoutHoldPort` hold → `REQUESTED` (+ `reviewStartedAt` or `autoApproveAfter`);
  - else auto-approve → `APPROVED` (+ `approvedAt`);
  - else `REQUESTED`.

  If the network is disabled by then, the row stays `REQUESTED` for an admin.
- **KYC rejected.** A rejection releases nothing. The row keeps waiting; the user can retake or cancel.

### KYC retake keeps what was accepted

- **Upload after a rejection.** In `KycService.upload`, when there is no open attempt and the newest
  attempt is `REJECTED`, the new `DRAFT` re-parents that attempt's `ACCEPTED` documents (the rows move
  and stay `ACCEPTED`). The rejected document stays on the old attempt as its record. The retaken photo
  then completes the set and `canSubmit` holds.
- **Approve** marks every document of the attempt `ACCEPTED`, as it does now.
- **Retention** follows the document rows, so a moved row is purged with its new attempt.
- **File name.** `kyc_documents.file_name` stores the multipart `originalFilename`: path stripped,
  control characters dropped, capped at 120 characters, null when blank. It is exposed as
  `KycDocumentDto.fileName` and `KycAdminDocumentDto.fileName`.

### Local private storage

- **Property.** `gcp.private-bucket.local-dir` (env `PRIVATE_FILES_LOCAL_DIR`) switches
  `PrivateFileService` to a directory: `upload` writes the file, `delete` removes it.
- **Signed URLs.** `signedUrl` answers 501 "Not available on local storage".
- **Boot.** A WARN line is logged at boot.

Dev and the E2E stack both use it. Today neither can upload a KYC document at all.

### Comments that are no longer true

These comments claim the product has neither 2FA nor KYC, and are corrected:

- `CryptoSelfExclusionPayout.kt:110`
- `CryptoAutoWithdrawal.kt:23`
- `ApiErrorCode.kt:74` (`REPUTATION_REVERIFY_EMAIL`)
- `ReputationStandingPort.kt:10`
- `SponsorStatus.kt:6`

## Frontend

### Form (`wallet_withdraw_dialog.dart`)

- **Balance.** Three equal cells: Available · In escrow ("staked in N games") · Pending withdrawal
  ("N requests processing").
- **Networks.** Each network is a row with a radio, "TRC-20 · Tron" and "fee $1.00 · ~2 min".
- **Address.**
  - It is validated on every change and has three states:
    - empty: a neutral hint;
    - valid: "Address format is valid for {network}";
    - invalid: the current error.
  - Validity is part of `canProceed`.
  - The error clears as the field is edited.
  - A "Paste" suffix button uses `Clipboard.getData`. A refused clipboard is caught, as in
    `BrandPerkBlock`.
- **Over balance.** The notice names the escrow: "$45.00 is in escrow and frees up when your active
  games end" (that clause only when escrow > 0).
- **Over the daily limit.** The notice adds "Resets at 00:00 UTC" from `dailyResetsAt`.
- **Allowance.** Banners are live while typing, from the quote's unverified figures:
  - within the allowance: "No verification needed — $X left of your $Y no-KYC allowance";
  - past it: "This takes you past the $Y no-verification allowance ($X left)…".

  When it is past, the button reads "Verify identity to continue", and "Withdraw $X without it" stays
  as the second way out. The in-review line stays.

### Confirm step

- **Code.** The e-mailed code is unchanged.
- **Wait note.** "It cannot be called back" becomes "You can still cancel for free while the request is
  queued."
- **Deferred withdrawal.** A deferred withdrawal says it goes out by itself once the identity check
  passes, and submits with `awaitVerification: true`. Afterwards it goes to the verification page,
  unless the verification is already in review; then it goes to the withdrawal's own screen.

### Status (`wallet_withdraw_status_dialog.dart`)

- **Steps.** Every step carries its time:
  - Queued: `createdAt`;
  - Quick manual check: `reviewStartedAt`;
  - Processing: `approvedAt`;
  - Sent: `submittedAt`;
  - Credited to your wallet: `completedAt`.

  The Credited step adds "Total time: N minutes".
- **Queued note.** "Position N in the payout queue. You can cancel — funds return to your balance
  instantly."
- **Actions by stage:**
  - **Queued and `cancellable`:** "Cancel withdrawal", plus the free-cancel note.
  - **Under review:** the "Why this withdrawal is being checked" panel, with impersonal copy and three
    points: money reserved; most reviews finish within `reviewEtaHours` hours; nothing is needed from
    you. Plus "Talk to a human", a `mailto:` to `supportEmail` naming the withdrawal id.
  - **Completed:** "View history" and "Close".
  - **In flight:** the live note.
  - **Refused:** the refusal panel.
  - **Every stage** keeps a way to close.
- **New states:**
  - **Cancelled:** the chip "Cancelled", a "Cancelled by you" step, and a panel saying the money is back.
  - **Awaiting KYC:** the chip "Waiting for verification", an identity-check hold step and a
    "Verify identity" action while the check is not in review. It is cancellable.

### History (`wallet_tab.dart`)

- **Layout.** On a wide card it is a table: Date · Network · Amount · Status · Tx, with a header row. On
  a phone it stays a tile list. The filters stay.
- **Status.** Each status is a `DepositStatusPill` in three tones, with these labels:
  - "Credited";
  - "Manual review" (`requested` + `isUnderReview`, the same reading as the status screen);
  - "Cancelled by you";
  - "Waiting for verification";
  - "Processing" / "Queued".
- **Tx.** A short hash with ↗, or "—".
- **Subtitle.** "All networks · newest first".

### KYC (`kyc_verification_page.dart`, `kyc_document_tile.dart`)

- **Gate:**
  - the allowance meter (`RgUsageBar`), "$420 withdrawn without KYC · $500 allowance", read from the
    wallet quote through the wallet feature's `integration/` (the quote owns those figures);
  - copy using the same figures;
  - a banner when a withdrawal is waiting for this check;
  - "Withdraw $X without it" while some allowance remains.
- **Selfie.** The selfie tile offers "Take a selfie" through `image_picker` (`ImageSource.camera`, front
  camera). On desktop web that falls back to choosing a file. The ID tile keeps `file_picker`. iOS gets
  `NSCameraUsageDescription`.
- **In review:**
  - a pill "In review · ≈ N h";
  - every document shows its file name and its upload time;
  - "Your withdrawal stays queued and proceeds automatically the moment you're approved", only while a
    waiting withdrawal exists.
- **Approved.** The document list and "Continue withdrawal". That opens the withdrawal released by the
  approval if there is one (the newest pending), and otherwise the form.
- **Rejected:**
  - each document shows "Retake" or "Accepted";
  - only the rejected one has an upload control ("Upload a new photo");
  - the tips;
  - "Talk to support".
- **Draft after a retake.** A carried-over accepted document shows "Accepted" with no Replace.

## E2E

There are two Patrol web files, with a new marker `// e2e-needs: wallet <role>` in `tool/e2e_web.sh`.

**Stack** (`scripts/e2e-stack.sh` with `E2E_CHAIN=anvil`):

- its own `pc2e-e2e-anvil` on :18545, with `--block-time 1`;
- the mock tokens, deployed by `deploy.sh`;
- the hot wallet minted USDT/USDC;
- the jar with ETH enabled on that RPC, chain 31337, Anvil's mnemonic and hot wallet, 1 confirmation, a
  fast withdrawal tick, `KYC_ALLOWANCE_ENFORCE=true` with a $100 lifetime allowance, and
  `PRIVATE_FILES_LOCAL_DIR` under the run dir.

The dev stack on :8545 is never touched.

**Seed** (`scripts/e2e-wallet.sh withdraw|kyc`):

- funds e2eWhite by SQL through `e2e-fund.sh`;
- grants ADMIN to e2eBlack;
- for `kyc`, uploads both photos over HTTP, submits, and rejects as the admin with an ID reason only
  (the selfie is accepted).

Exports reach the test as `E2E_WALLET_*` dart-defines.

**`withdraw_test.dart`:**

1. An invalid address shows its error live, and the error clears when the address is fixed.
2. $250 shows the KYC banner and "Verify identity to continue".
3. $60 → confirm → "Queued", position 1.
4. Cancel → "Cancelled by you", and the balance pill is back.
5. A second $60 withdrawal is approved by the test as the admin over HTTP. The Anvil broadcast takes the
   screen to "Credited" by itself, with a short hash and the total time.
6. History shows "Credited" and "Cancelled by you".

**`kyc_test.dart`:**

1. The seeded rejection is the starting state.
2. $250 → "Verify identity to continue" → a deferred withdrawal.
3. The rejected page: the reason, and no Replace on the selfie.
4. `$.platform.web.uploadFile` uploads a new ID → Submit → "In review", with the file names.
5. The test approves as the admin → the page turns approved by itself → "Continue withdrawal".
6. The withdrawal is now queued. This proves the automatic continuation.

## Testing and delivery

- **TDD per slice.** A red test commit `test(...)`, then `feat(...)` or `fix(...)`.
- **Back.**
  - Mockito unit tests in the existing classes (`CryptoWithdrawalServiceTest`, `KycServiceTest`, …).
  - Postgres tests for the row lock (approve after cancel → 409, money released once), for
    re-parenting, and for the queue count.
  - Migration tests.
- **Front.**
  - Widget tests in the existing files: `wallet_withdraw_dialog_test`, `wallet_withdraw_status_test`,
    `wallet_tab_test`, `kyc_verification_page_test`.
  - Mapper tests for every new field.
  - `E2eKeys` for every control a Patrol test touches, each with a widget test that it is there.
- **Order.** The back slices land first, because they are the DTO contract. Then the front, then the
  E2E. `tool/e2e_web.sh --all` must pass.
- **Jira.**
  - Features under EG-7 (Wallet).
  - Their own Bug tickets: the KYC retake that loses the accepted document, and the address error that
    never clears.
  - The E2E work under EG-49.
- **Push.** Nothing is pushed until the owner says so.

## Corrections after the code review (2026-10-15)

A second pass against the code changed or added the following. Where this section disagrees with
anything above, this section wins.

### Pre-existing money defects, fixed first

Each defect has its own Bug ticket.

**EG-581: a decision overwritten by a stale copy.** `CryptoWithdrawalProcessor.broadcastApproved`
reads `findAllByStatus(APPROVED)` and sends the copy it read without reading again. The ETH sender
saves `copy(PROCESSING, …)` from that copy, so a reject committing in between is overwritten: the
money is refunded and sent. `approve`, `reject` and `releaseExpiredHold` have the same problem against
each other.

The fix:
- A `CryptoWithdrawalRowLock` fragment (find → lock → refresh, like `TribunalCaseRowLock`) guards every
  admin and clock decision.
- The sender claims the row with a conditional update:
  `UPDATE … SET status = PROCESSING, … , updated_at = :now WHERE id = :id AND status = 'APPROVED' AND tx_hash IS NULL`.
  For ETH this replaces the write-ahead save inside `withNextNonce`; 0 rows → nothing is broadcast and
  the nonce goes back. TRX signs, claims, then broadcasts; a failed broadcast is put back to APPROVED
  by another conditional update.
- APPROVED rows are sent oldest first.

**EG-582: completion or failure moving money twice.** `complete` (settle, then save) and `fail`
(release, then save) are two transactions each. If the save fails, the next poll moves the money
again. Each processor transition becomes one transaction in a new `CryptoWithdrawalSettlement`: it
takes the row lock, re-checks PROCESSING, then moves the money and the status together.

### Status sets

- `AWAITING_KYC` joins `PENDING_STATUSES`. `escrowUsd` is derived as `pending − pendingHold`, so a
  reserved row outside the set would show as escrow.
- The lifetime no-KYC sum uses its own `LIFETIME_STATUSES`, without `AWAITING_KYC`. The daily limit
  keeps counting it.

### Queue order

`queued_at` (V140) is set every time a row enters `REQUESTED`: at create, at KYC release, and on a dead
tx past `maxResends`. Queue position, the admin list and the sender's order all use it. `createdAt`
would let a request released after KYC jump ahead of everyone.

### Waiting for KYC

- `/wallet/withdrawal-code` also takes `awaitVerification`. Without it a deferred withdrawal could
  never get its code once the code is enabled.
- An admin may reject an `AWAITING_KYC` row.
- A partial unique index allows one `AWAITING_KYC` row per account, backing the service check.
- The release listener re-checks `isVerified`.
- A backstop in `CryptoPayoutHoldSchedule` releases rows still waiting on an account that is already
  verified, or when the allowance is no longer enforced. This closes the create-versus-approve race.
- `kyc_released_at` (V140, in the DTO) is what "Continue withdrawal" opens.

### Smaller corrections

- `toDto()` is a pure extension, so the service supplies `queuePosition`.
- `CryptoWithdrawal.copy()` carries every new column. `KycDocument.copy()` gains `verification`.
- **KYC retake.**
  - Only `ACCEPTED` documents that still have an `objectKey` are carried over; a purged row has no file.
  - The move is a `@Modifying` update of `verification_id`.
  - `file_name` is personal data, and `KycRetentionService.purge()` nulls it.
- **Fair-play lock.** `LockGate` lets `/settings/verification` through, as it already lets
  `/wallet/withdraw*` through. The owner decided that a locked player may withdraw at any time, so they
  may also pass the check a larger withdrawal needs.
- **Decoding.** The front decodes the withdrawal status strictly, and an unknown value fails the whole
  `GET /wallet/withdrawals`. The first front slice adds an `UNKNOWN` fallback.
- **Deploy order.** The back goes to every replica before the front. A rollback must target a build at
  least as new as V140, whose enum knows the new statuses.
- **Admin approve.** It keeps answering 400 for a row that is not `REQUESTED`.

### E2E specifics

- `scripts/local-crypto/MockErc20.bin` is committed, and `foundry.toml` pins solc. The E2E deploy runs
  `cast send --create`, so it needs no forge and no compiler download.
- Patrol's `uploadFile` waits for the next file chooser. A spike settles whether a Patrol tap opens
  one. If it does not, the test overrides a `KycImagePicker` port, and everything after the pick stays
  real.

### Tickets

| Ticket | Type | Subject |
|---|---|---|
| EG-581 | Bug | decision race |
| EG-582 | Bug | double money move |
| EG-583 | Bug | KYC retake |
| EG-584 | Bug | address error |
| EG-585 | Feature | cancel |
| EG-586 | Feature | timeline |
| EG-587 | Feature | waiting for KYC |
| EG-588 | Feature | form |
| EG-589 | Feature | history |
| EG-590 | Feature | KYC page |
| EG-591 | Task | local storage |
| EG-592 | Task | E2E |

## Out of scope

- the Polygon network;
- a TOTP authenticator;
- a 30-day history window;
- invented statistics;
- e-mail notifications at each step;
- an admin UI for KYC and withdrawals.

The admin side stays the JSON endpoints.
