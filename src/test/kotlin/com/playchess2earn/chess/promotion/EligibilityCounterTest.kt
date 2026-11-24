package com.playchess2earn.chess.promotion

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class EligibilityCounterTest {
    private fun round(
        opponent: Long,
        bet: String = "0",
        type: String = "PUBLIC",
        halfMoves: Int = 60,
        annulled: Boolean = false,
        service: Boolean = false,
        id: Int = 1,
    ) = CountableRound(
        gameId = "g$id",
        roundNumber = 1,
        opponentId = opponent,
        halfMoves = halfMoves,
        bet = BigDecimal(bet),
        gameType = type,
        annulled = annulled,
        opponentIsService = service,
    )

    @Test
    fun `fifty finished games in the week make a player eligible`() {
        val rule = EligibilityRule(minGames = 50)
        val rounds = (1..50).map { round(opponent = it.toLong(), id = it) }

        val progress = EligibilityCounter.count(rule, rounds, emptySet())

        assertThat(progress.counted).isEqualTo(50)
        assertThat(progress.isEligible).isTrue()
        assertThat(progress.excluded).isEmpty()
    }

    @Test
    fun `games against an account the collusion system links to the player do not count`() {
        val rule = EligibilityRule(minGames = 3)
        val rounds = listOf(round(7), round(7), round(8), round(9))

        val progress = EligibilityCounter.count(rule, rounds, linkedAccounts = setOf(7L))

        assertThat(progress.counted).isEqualTo(2)
        assertThat(progress.isEligible).isFalse()
        assertThat(progress.excluded).containsEntry(PromotionExclusionReason.LINKED_OPPONENT, 2)
    }

    @Test
    fun `games against a service account or a bot do not count`() {
        val rule = EligibilityRule(minGames = 1)

        val progress = EligibilityCounter.count(rule, listOf(round(5, service = true), round(6)), emptySet())

        assertThat(progress.counted).isEqualTo(1)
        assertThat(progress.excluded).containsEntry(PromotionExclusionReason.SERVICE_OPPONENT, 1)
    }

    @Test
    fun `a campaign may choose to count linked and service opponents after all`() {
        val rule = EligibilityRule(minGames = 2, excludeServiceOpponents = false, excludeLinkedOpponents = false)

        val progress = EligibilityCounter.count(rule, listOf(round(5, service = true), round(7)), setOf(7L))

        assertThat(progress.counted).isEqualTo(2)
    }

    @Test
    fun `an annulled round never counts and says so before any other reason`() {
        val rule = EligibilityRule(minGames = 1, gameKind = PromotionGameKind.STAKED)

        val progress = EligibilityCounter.count(rule, listOf(round(5, annulled = true, service = true)), emptySet())

        assertThat(progress.excluded).containsExactlyEntriesOf(mapOf(PromotionExclusionReason.ANNULLED to 1))
    }

    @Test
    fun `a staked-only campaign leaves casual and free tournament rounds out`() {
        val rule = EligibilityRule(minGames = 1, gameKind = PromotionGameKind.STAKED)
        val rounds = listOf(round(1, bet = "5.00"), round(2), round(3, type = "TOURNAMENT"))

        val progress = EligibilityCounter.count(rule, rounds, emptySet())

        assertThat(progress.counted).isEqualTo(1)
        assertThat(progress.excluded).containsEntry(PromotionExclusionReason.NOT_STAKED, 2)
    }

    @Test
    fun `a rated-only campaign counts staked and tournament rounds and leaves casual ones out`() {
        val rule = EligibilityRule(minGames = 1, gameKind = PromotionGameKind.RATED)
        val rounds = listOf(round(1, bet = "5.00"), round(2), round(3, type = "TOURNAMENT"))

        val progress = EligibilityCounter.count(rule, rounds, emptySet())

        assertThat(progress.counted).isEqualTo(2)
        assertThat(progress.excluded).containsEntry(PromotionExclusionReason.NOT_RATED, 1)
    }

    @Test
    fun `a round shorter than the minimum number of moves does not count`() {
        val rule = EligibilityRule(minGames = 1, minMoves = 10)
        val rounds = listOf(round(1, halfMoves = 19), round(2, halfMoves = 20))

        val progress = EligibilityCounter.count(rule, rounds, emptySet())

        assertThat(progress.counted).isEqualTo(1)
        assertThat(progress.excluded).containsEntry(PromotionExclusionReason.TOO_SHORT, 1)
    }

    @Test
    fun `enough games against too few different opponents is not eligible`() {
        val rule = EligibilityRule(minGames = 4, minDistinctOpponents = 3)
        val rounds = listOf(round(1), round(1), round(2), round(2))

        val progress = EligibilityCounter.count(rule, rounds, emptySet())

        assertThat(progress.counted).isEqualTo(4)
        assertThat(progress.distinctOpponents).isEqualTo(2)
        assertThat(progress.isEligible).isFalse()
    }

    @Test
    fun `the reasons always add up to the rounds left out`() {
        val rule = EligibilityRule(minGames = 1, gameKind = PromotionGameKind.STAKED, minMoves = 5)
        val rounds =
            listOf(
                round(1, bet = "1.00"),
                round(2, annulled = true),
                round(3, service = true),
                round(4),
                round(5, bet = "1.00", halfMoves = 3),
                round(6, bet = "1.00"),
            )

        val progress = EligibilityCounter.count(rule, rounds, setOf(6L))

        assertThat(progress.counted + progress.excluded.values.sum()).isEqualTo(rounds.size)
        assertThat(progress.excluded.keys).containsExactlyInAnyOrder(
            PromotionExclusionReason.ANNULLED,
            PromotionExclusionReason.SERVICE_OPPONENT,
            PromotionExclusionReason.NOT_STAKED,
            PromotionExclusionReason.TOO_SHORT,
            PromotionExclusionReason.LINKED_OPPONENT,
        )
    }
}
