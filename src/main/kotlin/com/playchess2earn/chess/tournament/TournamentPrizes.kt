package com.playchess2earn.chess.tournament

import java.math.BigDecimal
import java.math.RoundingMode

/** One paying place: what it is worth, and how much of that the sponsor put in. */
data class TournamentPrizePlace(
    val place: Int,
    val amount: BigDecimal,
    val sponsorBoost: BigDecimal,
) {
    /** The amount before the sponsor's contribution — the struck-through figure in the UI. */
    val base: BigDecimal
        get() = amount.subtract(sponsorBoost)
}

/**
 * The prize ladder, computed from a tournament's stored terms.
 *
 * Pure by design — no repositories, no clock, no balances. The lobby row, the
 * tournament header and (from the settlement stage) the payout all read the same
 * numbers from here, so what a player was shown is exactly what they are paid.
 *
 * Two distributions, because the two funding models are genuinely different
 * problems. A funded tournament advertised exact per-place amounts, so those
 * amounts are stored and paid verbatim. A paid-entry pool is not known until the
 * field is, so it is divided by basis points, with the undividable cents going
 * to first place — the same rule puzzle settlement uses.
 *
 * The sponsor contribution is added on top of either, per place, and is never
 * raked: it is the brand's money, not the house's revenue.
 */
object TournamentPrizes {
    private val BPS = BigDecimal(10_000)

    /**
     * The pool as it stands with [entries] players registered.
     *
     * For a paid-entry event this grows with every join, which is what the
     * lobby's pool meter shows.
     */
    fun poolFor(
        tournament: Tournament,
        entries: Long,
    ): BigDecimal =
        when (tournament.prizeModel) {
            TournamentPrizeModel.FREE -> {
                // Zero unless a brand put money in. A free event with a boost
                // still advertises a pool and still pays a ladder, and
                // settlement refuses to distribute more than the pool it is
                // told about — reading this as a flat zero made a boosted free
                // event unsettleable.
                tournament.sponsorAmount.setScale(2, RoundingMode.HALF_UP)
            }

            TournamentPrizeModel.FUNDED -> {
                tournament.prizeFund.add(tournament.sponsorAmount).setScale(2, RoundingMode.HALF_UP)
            }

            TournamentPrizeModel.PAID_ENTRY -> {
                afterRake(tournament.entryFee.multiply(BigDecimal(entries)), tournament.rakeBps)
                    .add(tournament.sponsorAmount)
                    .setScale(2, RoundingMode.HALF_UP)
            }
        }

    /** [gross] less the house cut, rounded down to the cent so the house never overpays itself. */
    fun afterRake(
        gross: BigDecimal,
        rakeBps: Int,
    ): BigDecimal =
        gross
            .multiply(BPS.subtract(BigDecimal(rakeBps)))
            .divide(BPS, 2, RoundingMode.DOWN)

    /**
     * The paying places for a pool of [pool].
     *
     * [pool] must already include the sponsor contribution — this splits the
     * entries part and layers the sponsor's per-place boost on top, so the two
     * are never mixed into one rounding.
     *
     * [entries] is how many players there are to pay. A paid-entry pool is
     * split among the places that exist, in the ladder's own proportions: two
     * players on 50 / 30 / 20 are paid 62.5 / 37.5. Splitting it three ways
     * regardless left the third share with the house, which kept 29.6% of an
     * event advertised at 12% (EG-728). A funded ladder and a sponsor's boost
     * are fixed amounts somebody else put up, and are not re-divided.
     */
    fun placesFor(
        tournament: Tournament,
        pool: BigDecimal,
        entries: Long,
    ): List<TournamentPrizePlace> {
        val boosts = tournament.sponsorAmounts

        val bases: List<BigDecimal> =
            when (tournament.prizeModel) {
                TournamentPrizeModel.FREE -> {
                    emptyList()
                }

                TournamentPrizeModel.FUNDED -> {
                    tournament.fundAmounts
                }

                TournamentPrizeModel.PAID_ENTRY -> {
                    splitByBps(
                        pool.subtract(tournament.sponsorAmount),
                        tournament.splitBps.take(entries.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()),
                    )
                }
            }

        val depth = maxOf(bases.size, boosts.size)

        return (0 until depth)
            .map { index ->
                val base = bases.getOrElse(index) { BigDecimal.ZERO }
                val boost = boosts.getOrElse(index) { BigDecimal.ZERO }

                TournamentPrizePlace(
                    place = index + 1,
                    amount = base.add(boost).setScale(2, RoundingMode.HALF_UP),
                    sponsorBoost = boost.setScale(2, RoundingMode.HALF_UP),
                )
            }.filter { it.amount > BigDecimal.ZERO }
    }

    /**
     * Divides [pool] by [splitBps], best place first, rounding each share down
     * and handing the leftover cents to first place. Rounding down first is what
     * guarantees the shares never sum to more than the pool.
     *
     * The shares are weights, taken against their own sum: a ladder cut short
     * to the places that exist still pays out the whole pool.
     */
    fun splitByBps(
        pool: BigDecimal,
        splitBps: List<Int>,
    ): List<BigDecimal> {
        if (pool <= BigDecimal.ZERO || splitBps.isEmpty()) return emptyList()

        val weight = BigDecimal(splitBps.sum())

        if (weight <= BigDecimal.ZERO) return emptyList()

        val shares =
            splitBps.map { bps ->
                pool.multiply(BigDecimal(bps)).divide(weight, 2, RoundingMode.DOWN)
            }
        val remainder = pool.subtract(shares.fold(BigDecimal.ZERO, BigDecimal::add))

        return shares.mapIndexed { index, share ->
            if (index == 0) share.add(remainder) else share
        }
    }
}
