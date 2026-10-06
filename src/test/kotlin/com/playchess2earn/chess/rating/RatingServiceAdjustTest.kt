package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Instant

/**
 * The compensating adjustment a fair-play refund applies.
 *
 * These pin what it does NOT do as hard as what it does. [RatingService.persist]
 * is forward-only and Glicko-2's volatility update is path-dependent, so the only
 * exact reversal of a game is a replay of every game since — which would rewrite
 * the ratings of everyone the player has faced. This moves the number and leaves
 * the machinery alone, and the copy shown to the player has to match that: "we
 * credited back the points that game cost you", never "your rating is corrected".
 */
class RatingServiceAdjustTest {
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val ratingHistoryRepository = mock(RatingHistoryRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val service = RatingService(userRatingRepository, ratingHistoryRepository, userRepository)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun existingRow() =
        UserRating(
            id = 5L,
            user = user,
            variant = GameVariant.CLASSIC,
            speed = Speed.BLITZ,
            rating = 1492.0,
            rd = 61.0,
            volatility = 0.0592,
            gamesCount = 137,
            peak = 1580.0,
            lowest = 1470.0,
            lastPlayedAt = Instant.parse("2026-06-11T20:14:00Z"),
        )

    private fun givenRow(row: UserRating? = existingRow()) {
        given(userRatingRepository.findByUserIdAndVariantAndSpeed(1L, GameVariant.CLASSIC, Speed.BLITZ))
            .willReturn(row)
        given(userRatingRepository.findAllByUserId(1L)).willReturn(listOfNotNull(row))
    }

    private fun adjust(points: Int = 8) =
        service.adjust(user, GameVariant.CLASSIC, Speed.BLITZ, points, "fairplay-restore-1531")

    private fun savedRow(): UserRating {
        val captor = ArgumentCaptor.forClass(UserRating::class.java)

        verify(userRatingRepository).save(nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `it moves the rating by the points given`() {
        givenRow()

        assertThat(adjust(8)).isEqualTo(8)
        assertThat(savedRow().rating).isEqualTo(1500.0)
    }

    /**
     * The honesty limits, in one assertion. The player's rating NUMBER is made
     * whole; their rating HISTORY is not.
     */
    @Test
    fun `it leaves rd volatility and games played alone`() {
        givenRow()

        adjust()

        val saved = savedRow()

        assertThat(saved.rd).isEqualTo(61.0)
        assertThat(saved.volatility).isEqualTo(0.0592)
        // The game happened. Pretending otherwise would be a different lie.
        assertThat(saved.gamesCount).isEqualTo(137)
    }

    @Test
    fun `it leaves peak and lowest alone`() {
        givenRow()

        adjust()

        val saved = savedRow()

        assertThat(saved.peak).isEqualTo(1580.0)
        assertThat(saved.lowest).isEqualTo(1470.0)
    }

    /** So the profile chart shows a labelled correction rather than a bare step. */
    @Test
    fun `it appends a history row under the synthetic game id`() {
        givenRow()

        adjust(8)

        val captor = ArgumentCaptor.forClass(RatingHistory::class.java)

        verify(ratingHistoryRepository).save(nn(captor.capture()))
        assertThat(captor.value.gameId).isEqualTo("fairplay-restore-1531")
        assertThat(captor.value.rating).isEqualTo(1500.0)
        assertThat(captor.value.rd).isEqualTo(61.0)
    }

    @Test
    fun `on a player with no row in that category it is a no-op`() {
        givenRow(row = null)

        assertThat(adjust()).isZero()

        verify(userRatingRepository, never()).save(nn(any(UserRating::class.java)))
        verify(ratingHistoryRepository, never()).save(nn(any(RatingHistory::class.java)))
    }

    @Test
    fun `a non-positive adjustment is refused`() {
        givenRow()

        assertThat(adjust(0)).isZero()
        assertThat(adjust(-10)).isZero()

        verify(userRatingRepository, never()).save(nn(any(UserRating::class.java)))
    }
}
