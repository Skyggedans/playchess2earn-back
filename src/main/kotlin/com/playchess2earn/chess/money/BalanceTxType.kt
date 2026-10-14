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
     * What a [FAIRPLAY_CLAWBACK] took, given back to the accused once an appeal
     * overturned the verdict that took it (EG-571), under the original case's
     * reference. The victim keeps the [FAIRPLAY_REFUND]: the platform carries
     * its own mistake, and nobody innocent is debited for it.
     *
     * Adding this value REQUIRED a migration widening the
     * `balance_transactions.type` CHECK — see V139.
     */
    FAIRPLAY_CLAWBACK_RETURN,
}
