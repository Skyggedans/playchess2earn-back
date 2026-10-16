package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService

/**
 * What one line of a brand's statement is, named from the ledger row behind
 * it (EG-610).
 *
 * One kind per row, never a sum: the statement has to add up to what the
 * payer's balance moved, and a line built from two rows could not be checked
 * against either. The names follow what the ledger actually writes. Launch
 * holds the fee and the mission budget in one row, so there is no separate
 * fee hold; money that comes back is a release, so there is no refund kind.
 */
enum class SponsorStatementKind {
    /** Launch: the fee and the mission budget, held in one row. */
    CAMPAIGN_RESERVED,

    /** Back from the campaign hold: before each mission payout, and the rest at close. */
    CAMPAIGN_RELEASED,

    /** A mission reward, out of the brand's balance. It names the campaign, not the mission. */
    MISSION_PAID,

    /** The platform's fee, charged at close on what the campaign used. */
    FEE_CHARGED,

    /** An event's prize boost, held when the event was created. */
    BOOST_ESCROWED,

    /** Everything the payer held on the event, back at settlement or cancel. */
    BOOST_RELEASED,

    /**
     * What the event's winners were paid from the boost. A `TOURNAMENT_LOSS`
     * when the payer also owed the event their own money, which only a
     * `mixed` event can show.
     */
    BOOST_PAID,
    ;

    companion object {
        /** The ledger types a campaign's legs are read for. */
        val CAMPAIGN_TYPES: Set<BalanceTxType> =
            setOf(
                BalanceTxType.GAME_RESERVE,
                BalanceTxType.GAME_RESERVE_RELEASE,
                BalanceTxType.SPONSORSHIP_SPEND,
                BalanceTxType.SPONSORSHIP_FEE,
            )

        /** The ledger types an event's legs are read for. */
        val EVENT_TYPES: Set<BalanceTxType> =
            setOf(
                BalanceTxType.GAME_RESERVE,
                BalanceTxType.GAME_RESERVE_RELEASE,
                BalanceTxType.SPONSORSHIP_SPEND,
                BalanceTxType.TOURNAMENT_LOSS,
            )

        /**
         * The kind of a row under [referenceType], or null for a pairing the
         * money paths never write — a fee under an event, a tournament loss
         * under a campaign. Both kinds of leg are read in one query with
         * both sets of types, so the pairing is checked here.
         */
        fun of(
            referenceType: String,
            type: BalanceTxType,
        ): SponsorStatementKind? =
            when (referenceType) {
                MoneyService.REF_SPONSORSHIP -> {
                    when (type) {
                        BalanceTxType.GAME_RESERVE -> CAMPAIGN_RESERVED
                        BalanceTxType.GAME_RESERVE_RELEASE -> CAMPAIGN_RELEASED
                        BalanceTxType.SPONSORSHIP_SPEND -> MISSION_PAID
                        BalanceTxType.SPONSORSHIP_FEE -> FEE_CHARGED
                        else -> null
                    }
                }

                MoneyService.REF_TOURNAMENT -> {
                    when (type) {
                        BalanceTxType.GAME_RESERVE -> BOOST_ESCROWED
                        BalanceTxType.GAME_RESERVE_RELEASE -> BOOST_RELEASED
                        BalanceTxType.SPONSORSHIP_SPEND, BalanceTxType.TOURNAMENT_LOSS -> BOOST_PAID
                        else -> null
                    }
                }

                else -> {
                    null
                }
            }
    }
}
