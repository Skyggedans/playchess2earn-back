# Paid AI game analysis (EG-807)

A finished round's AI recap and its coach questions are paid for with
**credits**, and credits are bought from the wallet's USD balance — the same
money as stakes. Every account starts with one welcome credit.

- **1 credit** unlocks one finished round for one player: its recap and
  `analysis-credits.questions-per-credit` (10) coach questions, general or
  about a move. Players and spectators alike pay; guests sign in first.
- **Each further credit** spent on that round adds 10 more questions, sold
  only once the round's own are used.
- A coach answer that is refused or fails gives its question back.
- There is no free daily allowance any more; `coach_question_usage` (V159) is
  no longer read or written.

## Endpoints

All are signed-in only except the recap. Errors are the usual
`{"error": <ApiErrorCode>, "message"}` body.

| Method + path | Body | Answer |
|---|---|---|
| `GET /analysis/credits` | — | `{balance, questionsPerCredit, packs: [{id, credits, priceUsd}]}` |
| `POST /analysis/credits/purchase` | `{packId, idempotencyKey}` | `{balance, credits, priceUsd, availableUsd, replayed}` |
| `GET /game/{gameId}/analysis/unlock?round=N` | — | `{unlocked, questionsLeft, creditBalance, questionsPerCredit}` |
| `POST /game/{gameId}/analysis/unlock` | `{round}` (optional; current round) | same as the GET |
| `GET /game/{gameId}/narrative?round=N&lang=xx` | — | `{status, text?, reason?}` — `LOCKED` with `reason` `GAME_NOT_FINISHED` / `SIGN_IN` / `UNLOCK` |
| `POST /game/{gameId}/coach` | unchanged | SSE `done` / `error` carry `remainingQuestions` (and the same number as `remainingFreeQuestions`) |

`priceUsd` is in whole cents. The packs are configuration
(`analysis-credits.packs`, `application.yml`): 10 for $1.00, 50 for $4.00,
200 for $12.00.

### Purchase

One transaction: the money moves and the credits are granted together, or
neither does. `idempotencyKey` is made by the client once per purchase
(8–64 of `[A-Za-z0-9_-]`) and sent again on a retry: a key already used
answers the first purchase again with `replayed: true` and moves nothing. The
key is checked under the player's credit-account row lock, and unique per
player in `analysis_credit_entries`.

Refusals, before anything moves:

| Status | Code | When |
|---|---|---|
| 400 | — | body invalid (no pack, malformed key) |
| 404 | — | no such pack |
| 403 | `GEO_BLOCKED` / `GEO_FREE_PLAY_ONLY` | the region does not offer real money, as for deposits and stakes |
| 423 | — | the account is locked |
| 423 | `RG_TIMEOUT_ACTIVE` / `RG_SELF_EXCLUDED` | a break the player set (`responsible.enforce` on) |
| 402 | `ANALYSIS_INSUFFICIENT_FUNDS` | available balance short of the price |
| 409 | `ANALYSIS_PURCHASE_KEY_REUSED` | the key already bought a different pack |
| 409 | — | the balance row changed under the purchase (optimistic lock); retry with the same key |

Not gated by `money.enforce`: the player spends their own real balance, as a
withdrawal does. A purchase is no stake and no loss, so neither the per-game
stake cap nor a loss limit applies to it; a timeout or self-exclusion does, and so does the region block deposits and stakes answer to. There is no KYC requirement. Spending a credit already held is not a money movement and is not region-gated.

The money side is one `balance_transactions` row of type
`AI_ANALYSIS_PURCHASE` under `AnalysisCreditPurchase`/<idempotency key>.

### Unlock

Spends a credit on the round only when it needs one: not unlocked yet, or
every question used. Otherwise it answers the state as it is and charges
nothing, so a second tap is free.

| Status | Code | When |
|---|---|---|
| 404 | — | no such game or round |
| 409 | `COACH_GAME_NOT_FINISHED` | the game is still being played |
| 409 | `COACH_ANALYSIS_NOT_READY` | the engine analysis is not READY |
| 503 | `COACH_UNAVAILABLE` | Claude is off or has no key |
| 402 | `ANALYSIS_NO_CREDITS` | no credit left |

### Recap

`PENDING` / `FAILED` come first, as before. Then an earlier round of a series
still being played reads `LOCKED` / `GAME_NOT_FINISHED` for everybody until
the series ends (the recap reads the engine's best moves), a guest `LOCKED` /
`SIGN_IN`, and a viewer who has not unlocked the round `LOCKED` / `UNLOCK`.

### Coach

Refused with 402 `ANALYSIS_LOCKED` for a round the asker has not unlocked and
402 `ANALYSIS_QUESTIONS_EXHAUSTED` once its questions are used; the other
EG-794 refusals are unchanged. `COACH_QUOTA_EXCEEDED` is gone.

## Storage (V161)

- `analysis_credit_accounts` — one row per player, opened with the welcome
  credit the first time anything buys or spends credits for them; a player
  with no row reads as holding it. There is no per-user backfill: every
  account, old or new, gets the credit once this way.
- `analysis_credit_entries` — the credits' own ledger: `WELCOME`, `PURCHASE`
  (pack, price, key), `UNLOCK` and `TOP_UP` (game, round).
- `analysis_unlocks` — per player and round: questions granted and used,
  credits spent.

Lock order: the credit account row, then the money balance or the unlock row;
a coach question takes only the unlock row.
