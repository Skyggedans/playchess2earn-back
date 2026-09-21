package com.playchess2earn.chess.game

import com.playchess2earn.chess.backfill.Change
import com.playchess2earn.chess.backfill.Plan
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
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
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The rating-history replay plans nothing once a history exists, and when it
 * does not, it names every player it will touch with their ratings before —
 * the replay itself, and the ratings after, belong to apply.
 */
class RatingBackfillTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val ratingHistoryRepository = mock(RatingHistoryRepository::class.java)
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val backfill = RatingBackfill(gameRepository, ratingService, ratingHistoryRepository, userRatingRepository)

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    /** A finished staked blitz game alice (white) won, played on 2026-09-01. */
    private fun stakedGame(
        id: String = "g1",
        bet: BigDecimal = BigDecimal.TEN,
        blackPlayer: User? = bob,
    ) = Game(
        id = id,
        lobby =
            LobbyGame(
                id = id,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                time = 300_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = alice,
                whitePlayer = alice,
                blackPlayer = blackPlayer,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = GameStatus.RESIGN,
        winnerSide = GameSide.WHITE,
    ).also { it.updatedAt = Date(1_756_684_800_000L) }

    private fun rating(
        user: User,
        value: Double,
    ) = UserRating(user = user, variant = GameVariant.CLASSIC, speed = Speed.BLITZ, rating = value)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** Mockito's `eq` returns null for the matcher; a Kotlin parameter that is not nullable needs it cast through. */
    private fun <T> eq(value: T): T = nn(org.mockito.ArgumentMatchers.eq(value))

    @Test
    fun `a history that exists means nothing is planned, and no game is read`() {
        given(ratingHistoryRepository.count()).willReturn(12L)

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
        verifyNoInteractions(gameRepository)
    }

    @Test
    fun `an empty history plans every player the replay will touch, with their ratings before`() {
        given(ratingHistoryRepository.count()).willReturn(0L)
        given(gameRepository.findRatedFinishedChronological(GameStatus.FINISHED)).willReturn(listOf(stakedGame()))
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOf(rating(alice, 1500.0)))
        given(userRatingRepository.findAllByUserId(2L)).willReturn(listOf(rating(bob, 1640.4)))

        val plan = backfill.plan()

        assertThat(plan.examined).isEqualTo(1)
        assertThat(plan.changes).containsExactly(
            Change("user:1", mapOf("CLASSIC/BLITZ" to 1500), emptyMap()),
            Change("user:2", mapOf("CLASSIC/BLITZ" to 1640), emptyMap()),
        )
        verify(ratingService, never()).settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any()))
    }

    @Test
    fun `applying replays the games in order and reports the ratings after`() {
        given(gameRepository.findRatedFinishedChronological(GameStatus.FINISHED)).willReturn(listOf(stakedGame()))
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
                1,
            )

        // Declared as Instant, not left to the platform type Date.toInstant()
        // returns: a matcher inferred from a platform type gets a null check
        // the mock's null cannot pass.
        val playedAt: Instant = Date(1_756_684_800_000L).toInstant()

        val applied = backfill.apply(plan)

        verify(ratingService).settleAt(
            eq(alice),
            eq(bob),
            eq(GameCategory(GameVariant.CLASSIC, Speed.BLITZ)),
            org.mockito.ArgumentMatchers.eq(1.0),
            eq("g1"),
            eq(playedAt),
        )
        assertThat(applied).containsExactly(
            Change("user:1", mapOf("CLASSIC/BLITZ" to 1500), mapOf("CLASSIC/BLITZ" to 1516)),
            Change("user:2", mapOf("CLASSIC/BLITZ" to 1640), mapOf("CLASSIC/BLITZ" to 1624)),
        )
        // The "after" is read after the replay, or it would be the "before" again.
        val order = inOrder(ratingService, userRatingRepository)
        order.verify(ratingService).settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any()))
        order.verify(userRatingRepository).findAllByUserId(1L)
    }

    @Test
    fun `a history that appeared since the plan is not replayed over`() {
        // Two replicas boot together: both planned the replay on an empty
        // history, one wrote it; the other checks again where it writes.
        given(ratingHistoryRepository.count()).willReturn(0L, 3L)
        given(gameRepository.findRatedFinishedChronological(GameStatus.FINISHED)).willReturn(listOf(stakedGame()))
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOf(rating(alice, 1500.0)))
        given(userRatingRepository.findAllByUserId(2L)).willReturn(listOf(rating(bob, 1640.4)))
        val plan = backfill.plan()

        assertThat(backfill.apply(plan)).isEmpty()
        verify(ratingService, never()).settleAt(nn(any()), nn(any()), nn(any()), anyDouble(), anyString(), nn(any()))
    }

    @Test
    fun `a game with an empty seat or no stake is not replayed`() {
        given(ratingHistoryRepository.count()).willReturn(0L)
        given(gameRepository.findRatedFinishedChronological(GameStatus.FINISHED)).willReturn(
            listOf(
                stakedGame("free", bet = BigDecimal.ZERO),
                stakedGame("empty", blackPlayer = null),
            ),
        )

        assertThat(backfill.plan()).isEqualTo(Plan.NOTHING)
    }
}
