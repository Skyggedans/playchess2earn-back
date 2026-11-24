package com.playchess2earn.chess.promotion

import java.math.BigDecimal

/** One finished round as the eligibility rule reads it. */
data class CountableRound(
    val gameId: String,
    val roundNumber: Int,
    val opponentId: Long,
    val halfMoves: Int,
    val bet: BigDecimal,
    /** `TOURNAMENT` for an arena or Swiss game; rated even with no stake. */
    val gameType: String?,
    val annulled: Boolean,
    val opponentIsService: Boolean,
)

/** Where a player stands against a campaign's eligibility rule. */
data class EligibilityProgress(
    val counted: Int,
    val required: Int,
    val distinctOpponents: Int,
    val requiredDistinctOpponents: Int,
    /** Every round that did not count, under the first reason it failed. */
    val excluded: Map<PromotionExclusionReason, Int>,
) {
    val isEligible: Boolean get() = counted >= required && distinctOpponents >= requiredDistinctOpponents
}

/**
 * Applies an [EligibilityRule] to a player's rounds. Pure: the rounds and the
 * accounts linked to the player are read by the caller.
 *
 * A round is checked in a fixed order — annulled, a service opponent, a
 * linked opponent, the kind of game, its length — and filed under the first
 * check it fails, so the reasons always add up to the rounds left out.
 */
object EligibilityCounter {
    fun count(
        rule: EligibilityRule,
        rounds: List<CountableRound>,
        linkedAccounts: Set<Long>,
    ): EligibilityProgress {
        val excluded = mutableMapOf<PromotionExclusionReason, Int>()
        val opponents = mutableSetOf<Long>()
        var counted = 0

        rounds.forEach { round ->
            val reason = reasonAgainst(rule, round, linkedAccounts)

            if (reason == null) {
                counted++
                opponents += round.opponentId
            } else {
                excluded.merge(reason, 1, Int::plus)
            }
        }

        return EligibilityProgress(
            counted = counted,
            required = rule.minGames,
            distinctOpponents = opponents.size,
            requiredDistinctOpponents = rule.minDistinctOpponents,
            excluded = excluded,
        )
    }

    private fun reasonAgainst(
        rule: EligibilityRule,
        round: CountableRound,
        linkedAccounts: Set<Long>,
    ): PromotionExclusionReason? {
        val staked = round.bet > BigDecimal.ZERO
        val rated = staked || round.gameType == TOURNAMENT

        return when {
            round.annulled -> PromotionExclusionReason.ANNULLED
            rule.excludeServiceOpponents && round.opponentIsService -> PromotionExclusionReason.SERVICE_OPPONENT
            rule.excludeLinkedOpponents && round.opponentId in linkedAccounts -> PromotionExclusionReason.LINKED_OPPONENT
            rule.gameKind == PromotionGameKind.STAKED && !staked -> PromotionExclusionReason.NOT_STAKED
            rule.gameKind == PromotionGameKind.RATED && !rated -> PromotionExclusionReason.NOT_RATED
            round.halfMoves < rule.minMoves * 2 -> PromotionExclusionReason.TOO_SHORT
            else -> null
        }
    }

    private const val TOURNAMENT = "TOURNAMENT"
}
