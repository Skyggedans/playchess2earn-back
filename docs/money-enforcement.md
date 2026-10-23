# Switching `money.enforce`

`MONEY_ENFORCE` (`money.enforce`, `MoneyProperties.enforce`) is the master
switch for real balances. With it off, `MoneyService` takes no stake, releases
nothing and settles nothing — paid games behave as they did before the ledger
existed. With it on, every stake moves money.

**The rule: flip it only when nothing is escrowed.** Not between two rounds of
a tournament, not while a staked game is running, not while a sponsored
campaign is paying missions. The switch is read at the moment of each call, and
a pot whose entries were taken under one setting and settled under the other
does not balance. No guard in the code can repair that: the money was never
moved in the first place. So it is an operational rule rather than something a
test can hold.

## What goes wrong mid-event

**Off → on, with an event already open.** The entries taken while it was off
escrowed nothing. The settlement now sees entries in its arithmetic that no
escrow backs and nets them anyway: a player whose entry was never charged is
debited for it out of their own available balance, and the pot pays out money
nobody put in. The "no escrow left" guard in `settle` / `settlePot` does *not*
save this. It only stops a pot where **nobody** escrowed anything. A pot that
mixes entries taken before the switch with entries taken after it does settle,
and charges the first group for money that was never collected.

**On → off, with an event already open.** The escrow stays where it is.
`cancelReserve`, `releasePartOfReserve`, `settle` and `settlePot` all return
without touching it, so the hold sits in `user_balances.pending_amount` for
good: not spendable, not refunded, and invisible to `holdsEscrow`, which
answers false with enforcement off. A player who leaves the event loses their
entry, and a staked rematch starts on a board that still holds the last
round's stake.

**Either way, the un-gated calls keep moving money.** `credit`, `debitUpTo`,
`reserveForWithdrawal`, `releaseWithdrawal` and `settleWithdrawal` are
deliberately not gated: deposits must be able to fund balances before
enforcement is ever switched on, and a fair-play clawback reverses what
actually moved rather than what the flag says today. Deposits, withdrawals,
referral bonuses and clawbacks are therefore unaffected by the switch, and are
not what this runbook is about.

## Before flipping it

1. Raise the maintenance wall (`POST /admin/maintenance`, ADMIN) and let the
   running games finish or be voided. The wall freezes clocks (EG-505), so a
   staked game resumes rather than flagging.
2. Check that nothing is escrowed. This is `heldByUser` as SQL — every row it
   returns is an open hold:

   ```sql
   select reference_type, reference_id, user_id, -sum(amount) as held
     from balance_transactions
    where type in ('GAME_RESERVE', 'GAME_RESERVE_RELEASE')
    group by reference_type, reference_id, user_id
   having -sum(amount) > 0
    order by held desc;
   ```

   Settle or cancel whatever it lists first — `LobbyGame` rows through the
   game's own settlement, `Tournament` / `MatchmakingPairing` / `PuzzleSession`
   / `Sponsorship` / `ModeratorBond` rows by finishing or cancelling the thing
   that holds them. Do not delete ledger rows to clear this query; the ledger
   is the source of truth reconciliation is rebuilt from.
3. Check that no event is open which *would* escrow on its next step: a
   registering or running tournament, a live campaign with mission budget left,
   an open matchmaking pool.
4. Then set `MONEY_ENFORCE` in `.env` and recreate both replicas (the value is
   read at boot). `PUZZLE_PAID_MODES`, `TOURNAMENT_PAID` and `SPONSOR_ENFORCE`
   are ANDed with it, so they can stay as they are.
5. Lower the wall. Reconcile: `MoneyService.totalCustodyUsd()` against the
   on-chain float.

## If it was flipped mid-event anyway

Nothing is lost that the ledger cannot show you, but nothing repairs itself
either.

* Run the query above. A hold under a reference whose event is long finished is
  stranded escrow from an on → off flip; release it by settling or cancelling
  that reference under enforcement, not by editing the row.
* Grep the logs for `No USD balance for user` — a debit that found no balance
  row, a withdrawal that wrote no ledger line. Each one names the user, the
  amount and the reference, and each is a shortfall somebody has to decide
  about (`MoneyService.applyToAvailable`, `settleWithdrawal`,
  `releaseWithdrawal`).
* A player charged for an entry that was never taken is a `TOURNAMENT_LOSS` /
  `PUZZLE_LOSS` / `GAME_LOSS` row against a reference they hold no
  `GAME_RESERVE` for. Reverse it with an `ADJUSTMENT` credit; do not delete the
  row.
