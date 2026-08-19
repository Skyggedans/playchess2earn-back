# Auto-withdrawal — design

**Date:** 2026-08-18
**Repos:** `playchess2earn-back` (domain, scheduler, API), `playchess2earn` (settings UI)

## Context

Settings → Payments has offered an "Auto-withdraw" switch and a threshold field
since the section was built, and neither has ever done anything: both live in
`useState` in `payments_section.dart`. A player can set "withdraw automatically
above $100", close the page believing it, and nothing happens. Of all the stub
controls in Settings this is the one that makes a promise about money, so it is
the one worth building rather than deleting.

The backend already carries the whole payout mechanism.
`CryptoWithdrawalService.create()` validates the minimum and the rolling daily
limit, reserves funds (available → pending), asks `PayoutHoldPort` whether a
fair-play review is open, and either auto-approves or leaves the request for an
admin. `CryptoWithdrawalProcessor` sends and settles it. Auto-withdrawal
therefore adds no money logic at all: it is stored intent plus a scheduler that
calls the existing entry point.

## What this is not

`crypto.withdrawal.auto-approve-threshold-usd` defaults to `0`, which means
**every** withdrawal currently waits for a human. Auto-withdrawal files a
request; it does not move money on its own until a deployment raises that
threshold. The UI copy must say "request" and not "sent", or we ship the same
kind of lie we just removed from this very section.

## Decisions

**Destination address: whitelist from history.** Auto-withdrawal may only target
a `(network, token, toAddress)` triple that already carries a *completed*
withdrawal for this user. There is no 2FA and no KYC in the product, so a stored
free-form payout address would make auto-withdrawal an account-takeover
amplifier: take the account, point auto-withdrawal at your own address, and the
balance drains with the owner never seeing a withdrawal form. Requiring a prior
completed manual withdrawal means the attacker gains no destination they did not
already have.

**Amount: the excess only.** On trigger the request is
`UserBalance.availableAmount − threshold`, leaving the threshold on the balance
as a working float so the player can sit down to the next game immediately. Because the flat fee is deducted *from* the
amount, an excess below `minAmountUsd` (`max(5.00, fee + 0.01)`) is not filed at
all — it accumulates until it clears the floor, rather than being eaten by fees.

**Placement: the crypto module, its own table.** Not `user_settings`, whose row
is documented as replaced wholesale on every client autosave — a payout address
there would be rewritten by any settings save and blanked by any client that
predates the field. `crypto` already depends on `user` and `money`, so no new
module dependency appears.

## Data model

New table `crypto_auto_withdrawals`, one row per user, created on first `PUT`:

| column | type | notes |
|---|---|---|
| `id` | bigint PK | |
| `user_id` | bigint NOT NULL UNIQUE | FK → `users` |
| `enabled` | boolean NOT NULL | |
| `threshold_usd` | numeric(18,2) NOT NULL | |
| `network` | varchar NOT NULL | CHECK over `CryptoNetwork` values |
| `token` | varchar NOT NULL | CHECK over `CryptoToken` values |
| `to_address` | varchar NOT NULL | |
| `created_at`, `updated_at` | timestamptz NOT NULL | |

Migration `V71__crypto_auto_withdrawals.sql`.

A second migration `V72__notifications_type_check_auto_withdrawal.sql` widens
`notifications_type_check` for the new value, recreating the constraint with the
full current set — Hibernate does not widen it when the enum grows, and without
this the notification silently fails to persist (precedent: `V50`).

## Backend components

- `CryptoAutoWithdrawal` — entity, `crypto` package, same shape conventions as
  `CryptoWithdrawal`.
- `CryptoAutoWithdrawalRepository` — `findByUserId`, `findAllByEnabledTrue`.
- `CryptoAutoWithdrawalService`
  - `get(user)` — the row or a disabled default.
  - `save(user, dto)` — validates: threshold ≥ `minAmountUsd`; network enabled;
    the address triple appears in this user's `COMPLETED` withdrawals. Any
    failure is a 400 carrying the reason. The threshold floor is deliberate:
    a threshold under the minimum cannot leave a float smaller than the minimum
    anyway, and it rules out the always-empty-balance configuration that
    choosing "excess only" over "whole balance" was meant to avoid.
  - `payoutAddresses(user)` — the distinct completed `(network, token, address)`
    triples, so the client offers a choice rather than a text field.
- `CryptoAutoWithdrawalSchedule` — `@Scheduled(fixedDelayString =
  "${crypto.auto-withdrawal.check-rate-ms:3600000}")` + `@SchedulerLock`,
  modelled on `ReferralPayoutSchedule`: iterate enabled configs, each user in
  its own transaction, log and continue on failure so one bad row cannot stall
  the batch.
- `CryptoAutoWithdrawalRunner` — per user: read balance, compute
  `excess = available − threshold`, return early if `excess < minAmountUsd`,
  otherwise call `CryptoWithdrawalService.create()` with the stored triple and
  publish `AutoWithdrawalFiledEvent`. Every other guard (daily limit, hold,
  disabled service, disabled network, funds) is the existing one; none is
  duplicated here, and a refusal from `create()` is logged and left for the next
  tick rather than retried inside this one.

  No "last run at" bookkeeping is needed to avoid double-filing: `create()`
  reserves the funds, moving them from available to pending, so the next tick
  reads an `availableAmount` already below the threshold. The ledger is the
  idempotency key.

## API

Added to `CryptoWalletController`:

- `GET /wallet/auto-withdrawal` → `{enabled, thresholdUsd, network, token,
  toAddress, minThresholdUsd, availableAddresses[]}`
- `PUT /wallet/auto-withdrawal` ← `{enabled, thresholdUsd, network, token,
  toAddress}`

`availableAddresses` is the whitelist, so the form never offers a destination
the server would refuse.

## Notification

`NotificationType.AUTO_WITHDRAWAL_FILED`. `CryptoAutoWithdrawalRunner` publishes
an application event (the pattern `ChatService` and `GameService` already use);
the notification module consumes it. Money that moves without a word to its
owner is the failure mode this exists to prevent.

## Frontend

- `wallet_api.dart`: `getAutoWithdrawal()`, `saveAutoWithdrawal()`.
- Model + entity (`@Freezed`) + `auto_mappr` mapper, repository method, and use
  cases `get_wallet_auto_withdrawal_use_case.dart` /
  `save_wallet_auto_withdrawal_use_case.dart`, following the existing wallet
  layering exactly.
- `walletAutoWithdrawalProvider` + a `WalletActions.saveAutoWithdrawal` mutation
  that invalidates it.
- `PaymentsSection` stops holding local state: the switch, the threshold field
  and an address **select** (not a text field) bind to the provider. With an
  empty whitelist the section explains that one manual withdrawal is needed
  first and the switch is disabled. Copy says a request is filed for review.

## Testing

Backend: an address outside the whitelist is refused; a threshold under the
minimum is refused; an excess below `minAmountUsd` files nothing; a payout hold
does *not* block filing — `payoutHoldPort.holdReason()` only suppresses
`create()`'s auto-approval and stamps `holdReason`, so an account under
fair-play review still has its balance reserved by the scheduler every hour,
same as any other filing; the daily limit is respected; a second run over an
unchanged balance files no duplicate; a disabled config is skipped.

Frontend: the section renders the saved config from the provider; an empty
whitelist disables the switch and explains why; saving calls the use case;
the copy names a request rather than a transfer.

## Out of scope

2FA on changing the destination, KYC gating, per-network thresholds, and a
schedule ("every Friday") rather than a threshold.
