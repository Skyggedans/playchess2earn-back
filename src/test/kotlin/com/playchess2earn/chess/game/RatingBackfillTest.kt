package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.time.Instant

/**
 * The rating-history replay plans nothing once a history exists, and when it
 * does not, it names every player it will touch with their ratings before —
 * the replay itself, and the ratings after, belong to apply. What it replays,
 * and that the result is live play's, `RatingBackfillReplayTest` proves
 * against Postgres.
 */
class RatingBackfillTest {
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val ratingHistoryRepository = mock(RatingHistoryRepository::class.java)
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val backfill =
        RatingBackfill(gameRoundRepository, userRepository, ratingService, ratingHistoryRepository, userRatingRepository)

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /** A rated blitz round of game g1: [white] against [black], won by [winner], ended at [playedAt]. */
    private fun round(
        number: Int,
        white: User,
        black: User,
        winner: GameSide?,
        playedAt: Long,
    ): RatedRoundRow =
        object : RatedRoundRow {
            override val gameId = "g1"
            override val roundNumber = number
            override val whitePlayerId = white.id!!
            override val blackPlayerId = black.id!!
            override val winnerSide = winner?.name
            override val variant = GameVariant.CLASSIC.name
            override val timeLimit = "LIMITED"
            override val timeBase = 300_000
            override val timeIncrement = 0
            override val playedAt = playedAt
        }

    /** Alice won round 1 as white; round 2, the colours swapped, bob won as white. */
    private val series =
        listOf(
            round(1, alice, bob, GameSide.WHITE, ROUND_1_AT),
            round(2, bob, alice, GameSide.WHITE, ROUND_2_AT),
        )

    private fun rating(
        user: User,
        value: Double,
    ) = UserRating(user = user, variant = GameVariant.CLASSIC, speed = Speed.BLITZ, rating = value)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** Mockito's `eq` returns null for the matcher; a Kotlin parameter that is not nullable needs it cast through. */
    private fun <T> eq(value: T): T = nn(org.mockito.ArgumentMatchers.eq(value))

    private fun givenTheSeries() {
        given(gameRoundRepository.findRatedInPlayOrder(GameStatus.FINISHED.map { it.name })).willReturn(series)
        given(userRepository.findAllById(listOf(1L, 2L))).willReturn(listOf(alice, bob))
    }

    @Test
    fun `a history that exists means nothing is planned, and no round is read`() {
        given(ratingHistoryRepository.count()).willReturn(12L)

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
        verifyNoInteractions(gameRoundRepository)
    }

    @Test
    fun `an empty history plans every player the replay will touch, with their ratings before`() {
        given(ratingHistoryRepository.count()).willReturn(0L)
        givenTheSeries()
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOf(rating(alice, 1500.0)))
        given(userRatingRepository.findAllByUserId(2L)).willReturn(listOf(rating(bob, 1640.4)))

        val plan = backfill.plan()

        assertThat(plan.examined).`as`("rounds, not games").isEqualTo(2)
        assertThat(plan.changes).containsExactly(
            Change("user:1", mapOf("CLASSIC/BLITZ" to 1500), emptyMap()),
            Change("user:2", mapOf("CLASSIC/BLITZ" to 1640), emptyMap()),
        )
        verify(ratingService, never()).settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any()))
    }

    @Test
    fun `applying replays each round in its own seats, in order, and reports the ratings after`() {
        givenTheSeries()
        given(ratingService.settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any())))
            .willReturn(mock(RatingService.Settlement::class.java))
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOf(rating(alice, 1516.2)))
        given(userRatingRepository.findAllByUserId(2L)).willReturn(listOf(rating(bob, 1624.0)))
        val plan =
            Plan(
                listOf(
                    Change("user:1", mapOf("CLASSIC/BLITZ" to 1500), emptyMap()),
                    Change("user:2", mapOf("CLASSIC/BLITZ" to 1640), emptyMap()),
                ),
                2,
            )

        val applied = backfill.apply(plan)

        val blitz = GameCategory(GameVariant.CLASSIC, Speed.BLITZ)
        // Declared as Instant, not left to the platform type ofEpochMilli
        // returns: a matcher inferred from a platform type gets a null check
        // the mock's null cannot pass.
        val firstEnded: Instant = Instant.ofEpochMilli(ROUND_1_AT)
        val secondEnded: Instant = Instant.ofEpochMilli(ROUND_2_AT)
        val order = inOrder(ratingService, userRatingRepository)
        order.verify(ratingService).settleAt(
            eq(alice),
            eq(bob),
            eq(blitz),
            org.mockito.ArgumentMatchers.eq(1.0),
            eq("g1"),
            eq(firstEnded),
        )
        order.verify(ratingService).settleAt(
            eq(bob),
            eq(alice),
            eq(blitz),
            org.mockito.ArgumentMatchers.eq(1.0),
            eq("g1"),
            eq(secondEnded),
        )
        // The "after" is read after the replay, or it would be the "before" again.
        order.verify(userRatingRepository).findAllByUserId(1L)
        assertThat(applied).containsExactly(
            Change("user:1", mapOf("CLASSIC/BLITZ" to 1500), mapOf("CLASSIC/BLITZ" to 1516)),
            Change("user:2", mapOf("CLASSIC/BLITZ" to 1640), mapOf("CLASSIC/BLITZ" to 1624)),
        )
    }

    @Test
    fun `a history that appeared since the plan is not replayed over`() {
        // Two replicas boot together: both planned the replay on an empty
        // history, one wrote it; the other checks again where it writes.
        given(ratingHistoryRepository.count()).willReturn(0L, 3L)
        givenTheSeries()
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOf(rating(alice, 1500.0)))
        given(userRatingRepository.findAllByUserId(2L)).willReturn(listOf(rating(bob, 1640.4)))
        val plan = backfill.plan()

        assertThat(backfill.apply(plan)).isEmpty()
        verify(ratingService, never()).settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any()))
    }

    @Test
    fun `no rated round means nothing is planned`() {
        given(ratingHistoryRepository.count()).willReturn(0L)
        given(gameRoundRepository.findRatedInPlayOrder(GameStatus.FINISHED.map { it.name })).willReturn(emptyList())

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
    }

    private companion object {
        const val ROUND_1_AT = 1_756_684_800_000L
        const val ROUND_2_AT = 1_756_685_400_000L
    }
}
