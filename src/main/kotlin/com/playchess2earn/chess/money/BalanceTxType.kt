package com.playchess2earn.chess.money

/**
 * Every kind of movement the balance ledger records. One shared enum across
 * crypto, fiat, game play and manual corrections so a single
 * [BalanceTransaction] table is the whole audit trail.
 *
 * Adding a value here REQUIRES a Flyway migration widening the
 * `balance_transactions.type` CHECK constraint (DROP + re-ADD with the full set,
 * V21/V29 pattern) — `ddl-auto=update` will not touch the constraint and inserts
 * of the new value would fail.
 */
enum class BalanceTxType {
    CRYPTO_DEPOSIT,
    CRYPTO_WITHDRAWAL,
    FIAT_DEPOSIT,
    FIAT_WITHDRAWAL,
    GAME_RESERVE,
    GAME_RESERVE_RELEASE,
    GAME_WIN,
    GAME_LOSS,
    PUZZLE_WIN,
    PUZZLE_LOSS,
    TOURNAMENT_WIN,
    TOURNAMENT_LOSS,
    COMMISSION,
    REFERRAL_BONUS,
    ADJUSTMENT,

    /**
     * Taken back off a player a Tribunal convicted of cheating in a staked game.
     *
     * Best-effort by design: it takes whatever the available balance still holds
     * and never goes below zero, because by the time a panel decides, the money
     * has long since settled and may well have been withdrawn. The shortfall is
     * the platform's, and the victim is paid in full either way.
     */
    FAIRPLAY_CLAWBACK,

    /**
     * Paid to the player who lost a staked game to a confirmed cheat: their stake
     * plus the service fee the platform took on a game it should never have
     * settled.
     */
    FAIRPLAY_REFUND,

    /**
     * A brand's prize contribution, debited once the event has settled and only
     * for the part of it that reached a filled place. Whatever no player won
     * comes back instead, and it comes back as [GAME_RESERVE_RELEASE] — the
     * escrow arithmetic in `heldByUser` counts only the two reserve types, so a
     * bespoke refund value here would be invisible to it and would corrupt the
     * "no escrow left" guard for every module, not just this one.
     */
    SPONSORSHIP_SPEND,

    /**
     * The platform's service fee on a sponsorship campaign.
     *
     * Charged on the budget the brand commits, never on the prize contribution:
     * that is the brand's money on its way to a player, and `TournamentPrizes`
     * is explicit that it is not the house's revenue. Debited from the brand and
     * credited to nobody, the same implicit house cut `settle` already uses.
     */
    SPONSORSHIP_FEE,

    /**
     * A sponsor mission's reward, on the player's side of the ledger.
     *
     * The brand's side of the same movement is [SPONSORSHIP_SPEND], which
     * already means "a brand's contribution, debited once it reached a player".
     * The player's row gets its own value because a wallet that reads
     * "Sponsorship spend" to the person being paid describes the wrong party's
     * accounting.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V97.
     */
    MISSION_REWARD,

    /**
     * A moderator's good-faith bond, kept when they retired below the published
     * accuracy floor. Debited from them and credited to nobody — the same
     * implicit house cut [SPONSORSHIP_FEE] uses.
     *
     * There is deliberately no `MODERATOR_BOND_RETURNED`: a returned bond rides
     * [GAME_RESERVE_RELEASE], because `heldByUser` sums only the two reserve
     * types and a bespoke release value would be invisible to it — corrupting
     * the "no escrow left" guard for every module at once. V90 and V97 both
     * spell this out.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V101.
     */
    MODERATOR_BOND_SLASHED,

    /**
     * The cancel penalty (`money.cancel-penalty`), charged for an abort and for
     * a round voided against its no-show (EG-492), under the game's reference
     * `LobbyGame`/<game id> (EG-528). It used to be a [COMMISSION] row naming
     * no game, which nothing could tell from the house's fee on a win, nor tie
     * to the game it was charged for. Counted wherever [COMMISSION] is: a loss
     * against a loss limit, and no winnings.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V133.
     */
    CANCEL_PENALTY,

    /**
     * The fine a confirmed Tribunal case charges the convicted account, on top
     * of the [FAIRPLAY_CLAWBACK] — `tribunal.moderator.fine-pct` of the stake
     * they took off somebody (EG-667).
     *
     * This is the "fine pool" the moderator screen has promised candidates in
     * writing since it shipped, and the whole of it: every cent charged here is
     * credited straight back out as [MODERATOR_FEE], so the house takes nothing
     * from it. It is charged AFTER the clawback and on the same best-effort
     * terms (`debitUpTo`), because the victim's refund outranks the panel's pay:
     * a convicted account with nothing left pays no fine, and the panel earns
     * nothing for that case rather than the platform inventing the money.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V150.
     */
    FAIRPLAY_FINE,

    /**
     * One reviewer's share of a [FAIRPLAY_FINE] — the Tribunal panel's pay
     * (EG-667).
     *
     * Only the reviewers whose sealed vote matched the verdict are paid, the
     * same rule reviewer accuracy is scored on; a share is floored to whole
     * cents, and what will not divide is never charged in the first place. Its
     * own value rather than [ADJUSTMENT] or [COMMISSION] because a moderator
     * reading their wallet is being paid for work, and the Balance tab labels
     * it as such.
     *
     * Deliberately NOT counted in `EarningsQueryService.WINNINGS`: "Total
     * Winnings" is what a player won at the board, and this is a wage.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V150.
     */
    MODERATOR_FEE,

    /**
     * A [FAIRPLAY_FINE] given back to the accused once an appeal overturned the
     * verdict that charged it (EG-667), under the original case's reference.
     *
     * The panel keeps its [MODERATOR_FEE]: the reviewers read the evidence and
     * voted, and the platform carries its own mistake — the same decision
     * [FAIRPLAY_CLAWBACK_RETURN] records for the clawback (EG-571).
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V150.
     */
    FAIRPLAY_FINE_RETURN,

    /**
     * What a [FAIRPLAY_CLAWBACK] took, given back to the accused once an appeal
     * overturned the verdict that took it (EG-571), under the original case's
     * reference. The victim keeps the [FAIRPLAY_REFUND]: the platform carries
     * its own mistake, and nobody innocent is debited for it.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V139.
     */
    FAIRPLAY_CLAWBACK_RETURN,

    /**
     * A pack of AI game analysis credits, bought from the player's own balance
     * (EG-807), under `AnalysisCreditPurchase`/<the client's idempotency key>.
     *
     * Its own value because the wallet names what the money bought. Not a
     * loss, not winnings and not escrow: the player spent their own money on
     * a service, so neither a loss limit nor "Total Winnings" counts it, and
     * `heldByUser` never sees it.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V161.
     */
    AI_ANALYSIS_PURCHASE,

    /**
     * A promotion prize's bonus reaching available (EG-815): the whole of a
     * [BonusGrant] once the player has staked the wagering it asked for, under
     * `BonusGrant`/<grant id>.
     *
     * Written once per grant, at conversion and never at the prize: while it
     * is held a bonus is not available money, and a ledger row is a signed
     * change to available. Counted as winnings, like [REFERRAL_BONUS] and
     * [MISSION_REWARD], and never as a deposit or a loss.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V162.
     */
    PROMO_BONUS,
}
