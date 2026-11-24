# Promotions engine (EG-815)

A promotion is a campaign an admin writes: a period, who may take part, how
many attempts each player gets, a draw, and what the draw pays. The engine is
the `promotion` module; the bonus balance its cash prizes land on is in
`money` (`BonusService`). The only mechanic today is **Pawn Promotion**; the
campaign carries a `mechanic` enum and its own config block so another draw is
a new enum value, a new block and a new branch in `PromotionService.step`.

Nothing is seeded. There is no dev seed pattern in this repo, so a campaign
exists only once an admin creates and publishes one.

## Deploy order

**Back first.** The front only reads endpoints that do not exist before this
ships, and V162 rides with the back. No STOMP destination is added, so there
is no allow-list to deploy ahead of a subscription. The settings field
`showInPromoWinners` is defaulted on the way in, so the current client keeps
saving settings — but its autosave sends no such field and so resets it to
off, until the front sends it back (the `showToSpectators` precedent).

## Lifecycle

| Status | Who sees it | What can change |
| --- | --- | --- |
| `DRAFT` | admins | everything (`PUT`) |
| `ACTIVE` | everybody; **live** between `startsAt` (inclusive) and `endsAt` (exclusive), UTC | nothing but closing — the published odds are a promise |
| `CLOSED` | everybody (its page and winners stay readable) | nothing |

An attempt started while a campaign was live may be played on after `endsAt`;
nothing is played once an admin closes it.

## The draw: Pawn Promotion

A pawn starts on rank 2. Each player action is one step; the **server** rolls
`SecureRandom.nextInt(10000)` and compares it with that step's odds:

- `roll < captureBps` — **captured**: the attempt ends, keeping any gifts it
  picked up;
- `roll < captureBps + giftBps` — **advance with a gift** from the prize
  table's `GIFT` tier;
- otherwise — **advance**.

The step from rank 7 reaches rank 8 and **promotes**: a second roll,
`nextInt(totalWeight)`, picks the piece by `promotionWeights`, walking
KNIGHT, BISHOP, ROOK, QUEEN, KING in that order. KING is the jackpot. A gift
on the last step is paid and the pawn still promotes.

Every step is written to `promotion_steps`: attempt id, step number (1 = rank
2→3 … 6 = rank 7→8), the client's step key, the rank it left, the roll, the
outcome, the piece roll and the piece. A step request carries a client step
id; repeating it returns what the first request drew and rolls nothing. The
client chooses nothing about an outcome.

### Published odds

`GET /promotions/{id}` publishes odds computed from the same config the draw
reads (`PublishedOdds`), never typed in by hand:

- per step: `capture`, `gift`, `advance`, and `reach` — the chance a fresh pawn
  gets that far (the product of surviving every earlier step);
- `promotion` = Π (1 − capture_i);
- per piece: `promotion × weight / totalWeight`;
- `expectedGifts` = Σ reach_i × gift_i;
- `expectedCashUsd` per attempt at the table's prices, before caps and budget.

They are the odds of the draw. A capped or unaffordable cash tier pays a
trophy instead (below); the chance of landing on it does not change.

## Eligibility

Structured, never a script. The player's finished rounds (`game_rounds`, every
`GameStatus.FINISHED` status, one row per round of a rematch series) that
**ended** inside the campaign period are each checked in this order and filed
under the first rule they fail:

| Reason | Left out when |
| --- | --- |
| `ANNULLED` | a fair-play verdict annulled the round |
| `SERVICE_OPPONENT` | `excludeServiceOpponents` and the opponent holds the `SERVICE` role (the deploy canary; any bot account would be one) |
| `LINKED_OPPONENT` | `excludeLinkedOpponents` and the collusion system pairs the opponent with the player (below) |
| `NOT_STAKED` | `gameKind = STAKED` and the round had no stake |
| `NOT_RATED` | `gameKind = RATED` and the round was casual (rated = staked or a tournament game, `LobbyGame.isRated`) |
| `TOO_SHORT` | fewer than `2 × minMoves` half-moves |

A player is **eligible** once `counted ≥ minGames` and the counted rounds were
against at least `minDistinctOpponents` different accounts.

**Linked opponents** (`CollusionPeerService`): a `WIN_TRADING_PAIR` finding
naming both accounts that an admin has not dismissed, or an `ACTIVE`
account-link cluster holding both (same payout address, same session
fingerprint — the scans already fuse those). Oversize or dismissed clusters are
ignored: they were judged infrastructure or innocent. There is no device
signal: `AccountLinkSource.DEVICE_TOKEN` is declared and never emitted
(`device_tokens` keeps no owner history), and same-IP alone is corroborating
only, so it counts only through a cluster.

## Attempts

`pawnsOnEligibility` pawns on reaching eligibility, plus `extraPawns` for every
`extraEveryGames` counted rounds beyond `minGames`, never more than
`campaignCap` in all, never more than `dailyCap` attempts **started** per UTC
day. One pawn is on the board at a time: a start while one is in progress
returns it. A start carries a client attempt id; repeating it returns the
same attempt and spends nothing.

## Prizes, caps and budget

The prize table lists each tier (`GIFT`, `KNIGHT`, `BISHOP`, `ROOK`, `QUEEN`,
`KING`) once, as `CASH` with an `amountUsd`, or `TROPHY`. A `CASH` tier may
carry an `issueCap` per campaign. Every prize is issued under the campaign's
row lock:

1. a `TROPHY` tier is recorded and pays nothing;
2. a `CASH` tier whose `issueCap` is reached falls back, with
   `fallbackReason = TIER_CAP`;
3. a `CASH` tier whose amount would take `budgetUsedUsd` past `budgetUsd`
   falls back, with `fallbackReason = BUDGET_EXHAUSTED`;
4. otherwise `budgetUsedUsd` grows by the amount and the cash is granted as a
   bonus.

**The fallback is AI analysis credits** (EG-807): a tier's `fallbackCredits`
are given through `AnalysisCreditService.grantPromotional` as a `PROMO` entry
in `analysis_credit_entries`, keyed `PromotionPrize:<prize id>` so it is paid
once, and the prize is issued as `AI_CREDITS` with `credits` set. A tier with
no `fallbackCredits` falls back to a `TROPHY` instead: the win is recorded
(and shown in the feed with amount 0) and pays nothing. Suggested credits:
knight 1, bishop 2, rook 3, queen 5, king 20, gift 1. A tier cannot be
configured as `AI_CREDITS` directly — credits are only ever a fallback.

## Payout: the bonus balance

`payoutType = BONUS` is the only one. A cash prize becomes a `bonus_grants` row
(`BonusService.grant`) holding `amount` and
`wageringRequired = amount × wageringMultiplier`. While held it is **not**
available money: it is not staked, escrowed, counted in `user_balances` or in
custody, and it writes no ledger row.

Every staked round that settles (`GameStakeSettledEvent`, with `money.enforce`
on) adds its stake to both players' active grants, oldest grant first, each
round once per player (`bonus_wagers`). Win, draw or loss all count: the stake
was at risk. When `wagered` reaches `wageringRequired` the grant is credited to
available as one **`PROMO_BONUS`** ledger row under `BonusGrant/<grant id>` and
turns `CONVERTED`. From there it is ordinary money; withdrawing it asks for KYC
like any withdrawal. `wageringMultiplier = 0` converts at the prize.
`PROMO_BONUS` counts as winnings on the profile.

**Expiry.** Each campaign sets `bonusExpiryDays` (1..365, default 30); a
grant expires that many days after the prize. A grant still `ACTIVE` at its
expiry is voided to `EXPIRED` by the hourly sweep (`BonusExpirySchedule`,
`money.bonus-expiry.check-rate-ms`), and a stake that settles after the expiry
voids it on the spot rather than converting it. Nothing is taken back and no
ledger row is written: a held grant never moved money. `GET /bonuses` shows
`expiresAt` on every grant.

## Gates

Every start and every step, before anything is locked or drawn:

| Refusal | Status | Code |
| --- | --- | --- |
| service account | 403 | — |
| account lock | 423 | — |
| responsible-play timeout | 423 | `RG_TIMEOUT_ACTIVE` |
| self-exclusion | 423 | `RG_SELF_EXCLUDED` |
| platform region rule (`GeoGuard.requireRealMoneyAllowed`) | 403 | `GEO_BLOCKED` / `GEO_FREE_PLAY_ONLY` |
| campaign `blockedCountries`, or not in a non-empty `allowedCountries`, or an unresolvable country while either list is set | 403 | `PROMO_REGION_EXCLUDED` |

Then: `PROMO_NOT_LIVE` (409), `PROMO_NOT_ELIGIBLE` (409), `PROMO_NO_PAWNS`
(409), `PROMO_DAILY_CAP` (409), `PROMO_ATTEMPT_FINISHED` (409).

## Endpoints

All times are epoch milliseconds, UTC.

### Public (`permitAll`)

- `GET /promotions` — live campaigns: `id, name, description, artUrl,
  mechanic, startsAt, endsAt, progress` (progress null for a guest).
- `GET /promotions/{id}` — a published campaign: the above plus `status, live,
  wageringMultiplier, prizes[] {tier, kind, amountUsd}, odds, winners[]
  {nickname, masked, tier, amountUsd, credits, wonAt}, progress`. Winners are
  the 20 newest promoted pieces (gifts left out). A nickname is masked by
  default — the first two characters, `***`, the last one (`Morozov` →
  `Mo***v`; three characters keep the first and last, one or two the first
  alone) — and shown in full only for a player who turned on
  `showInPromoWinners` in `PUT /user/@me/settings` (default off; a self-exclusion
  turns it off). A draft is 404.

### Signed in

- `GET /promotions/{id}/progress` → `{counted, required, distinctOpponents,
  requiredDistinctOpponents, eligible, excluded {REASON: n}, pawnsEarned,
  pawnsUsed, pawnsAvailable, attemptsToday, dailyCap, gamesToNextPawn,
  canStart, openAttemptId}`.
- `POST /promotions/{id}/attempts` `{clientAttemptId}` (≤ 64 chars) → attempt
  `{id, campaignId, clientAttemptId, status, rank, promotedTier, startedAt,
  finishedAt, steps[], prizes[]}`.
- `GET /promotions/{id}/attempts/{attemptId}` → the caller's attempt.
- `POST /promotions/{id}/attempts/{attemptId}/steps` `{clientStepId}` →
  `{step {stepNumber, fromRank, toRank, outcome, roll, promotedTier}, prizes[]
  {tier, kind, amountUsd, fallbackReason, bonusGrantId}, attempt}`.
- `GET /bonuses` → `{heldUsd, grants[] {id, amountUsd, wageringRequiredUsd,
  wageredUsd, status (ACTIVE | CONVERTED | EXPIRED), source, grantedAt,
  convertedAt, expiresAt}}`.

### Admin (`ADMIN`, `/admin/promotions/**`)

- `GET /admin/promotions`, `GET /admin/promotions/{id}` — campaigns with every
  rule block and the computed odds.
- `POST /admin/promotions` — create a draft (body below).
- `PUT /admin/promotions/{id}` — replace a draft; 409 once published.
- `POST /admin/promotions/{id}/activate` — publish a draft; 400 if it has
  already ended.
- `POST /admin/promotions/{id}/close` — close for good.
- `GET /admin/promotions/{id}/stats` — `budgetUsd, budgetUsedUsd,
  budgetLeftUsd, participants, attemptsStarted / InProgress / Captured /
  Promoted, tiers[] {tier, configuredKind, issueCap, issuedCash, issuedTrophy,
  issuedCredits, fallbacks, paidUsd, creditsGranted}`.

No STOMP destination is added; the winners feed is read with the page.

## Config schema

```jsonc
{
  "name": "string ≤ 120, required",
  "description": "string ≤ 5000",
  "artUrl": "string ≤ 1024 | null",
  "startsAt": 0,              // epoch ms UTC, inclusive
  "endsAt": 0,                // epoch ms UTC, exclusive, > startsAt
  "mechanic": "PAWN_PROMOTION",
  "eligibility": {
    "minGames": 1,            // 1..10000
    "gameKind": "ANY | RATED | STAKED",
    "minMoves": 0,            // full moves, 0..200
    "minDistinctOpponents": 0,// 0..minGames
    "excludeServiceOpponents": true,
    "excludeLinkedOpponents": true
  },
  "attempts": {
    "pawnsOnEligibility": 1,  // 1..1000
    "extraPawns": 0,          // needs extraEveryGames > 0
    "extraEveryGames": 0,
    "dailyCap": null,         // ≥ 1 or null
    "campaignCap": null       // ≥ 1 or null
  },
  "prizes": [                 // each tier at most once
    { "tier": "GIFT | KNIGHT | BISHOP | ROOK | QUEEN | KING",
      "kind": "CASH | TROPHY",
      "amountUsd": "whole cents, required for CASH",
      "issueCap": null,
      "fallbackCredits": null }   // 1..1000; credits paid once the cap or budget is spent, null = trophy
  ],
  "pawnPromotion": {
    "steps": [ { "captureBps": 0, "giftBps": 0 } ],   // exactly 6, rank 2→3 first; capture + gift ≤ 10000
    "promotionWeights": { "KNIGHT": 0, "BISHOP": 0, "ROOK": 0, "QUEEN": 0, "KING": 0 }
  },
  "budgetUsd": "whole cents; > 0 when any tier is CASH",
  "payoutType": "BONUS",
  "wageringMultiplier": 0,    // 0..100
  "bonusExpiryDays": 30,      // 1..365
  "allowedCountries": ["DE"], // ISO alpha-2; empty = wherever GeoGuard allows
  "blockedCountries": []
}
```

Also refused: a piece with weight > 0 and no prize line, gift odds with no
`GIFT` line.

## Example: "50 games in a week"

```json
{
  "name": "Pawn Promotion week",
  "description": "Finish 50 rated games this week against at least 10 different opponents and push your pawn to the eighth rank.",
  "artUrl": "https://playinchess.com/static/promo/pawn-promotion.png",
  "startsAt": 1795132800000,
  "endsAt": 1795737600000,
  "mechanic": "PAWN_PROMOTION",
  "eligibility": {
    "minGames": 50,
    "gameKind": "RATED",
    "minMoves": 10,
    "minDistinctOpponents": 10,
    "excludeServiceOpponents": true,
    "excludeLinkedOpponents": true
  },
  "attempts": {
    "pawnsOnEligibility": 3,
    "extraPawns": 1,
    "extraEveryGames": 10,
    "dailyCap": 3,
    "campaignCap": 10
  },
  "prizes": [
    { "tier": "GIFT",   "kind": "CASH", "amountUsd": 0.25, "fallbackCredits": 1 },
    { "tier": "KNIGHT", "kind": "CASH", "amountUsd": 1.00, "fallbackCredits": 1 },
    { "tier": "BISHOP", "kind": "CASH", "amountUsd": 2.00, "fallbackCredits": 2 },
    { "tier": "ROOK",   "kind": "CASH", "amountUsd": 5.00, "issueCap": 200, "fallbackCredits": 3 },
    { "tier": "QUEEN",  "kind": "CASH", "amountUsd": 25.00, "issueCap": 20, "fallbackCredits": 5 },
    { "tier": "KING",   "kind": "CASH", "amountUsd": 500.00, "issueCap": 1, "fallbackCredits": 20 }
  ],
  "pawnPromotion": {
    "steps": [
      { "captureBps": 1000, "giftBps": 1500 },
      { "captureBps": 1500, "giftBps": 1500 },
      { "captureBps": 2000, "giftBps": 1000 },
      { "captureBps": 2500, "giftBps": 1000 },
      { "captureBps": 3000, "giftBps": 500 },
      { "captureBps": 3500, "giftBps": 500 }
    ],
    "promotionWeights": { "KNIGHT": 600, "BISHOP": 250, "ROOK": 110, "QUEEN": 39, "KING": 1 }
  },
  "budgetUsd": 1500.00,
  "payoutType": "BONUS",
  "wageringMultiplier": 5,
  "bonusExpiryDays": 30,
  "allowedCountries": [],
  "blockedCountries": ["GB"]
}
```

Its published odds: promotion = 0.9 × 0.85 × 0.8 × 0.75 × 0.7 × 0.65 ≈ 0.209;
a king ≈ 0.209 × 1/1000 ≈ 1 in 4 790 attempts; a queen ≈ 0.209 × 39/1000 ≈
0.8 %. A player who finishes 80 counted games has 3 + 3 = 6 pawns, at most 3
a day. A $25 queen lands as a $25 bonus and becomes withdrawable after $125 of
staked rounds settle within 30 days. The second king of the week, past its
cap of one, pays 20 analysis credits.

## Storage (V162)

`promotion_campaigns`, `promotion_participants`, `promotion_attempts`,
`promotion_steps`, `promotion_prizes`, `bonus_grants`, `bonus_wagers`; the
`balance_transactions.type` CHECK widened with `PROMO_BONUS` (V161's list
plus it); `analysis_credit_entries.kind` widened with `PROMO`; and
`user_settings.show_in_promo_winners` (boolean, default false).

Lock order: participant (a start) or attempt (a step) → campaign (a prize) →
bonus grant (wagering, oldest first) or AI credit account (a credits
fallback). An admin write takes the campaign alone.

## Decided rules (owner, EG-815)

- `minMoves` counts full moves: a round counts from `2 × minMoves` half-moves.
- An attempt already in progress may finish after `endsAt`, but not after an
  admin closes the campaign.
- Only settled staked game rounds count toward wagering — not tournament
  entries, puzzles or anything else.
