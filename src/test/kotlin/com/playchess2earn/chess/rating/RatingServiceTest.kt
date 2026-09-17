package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameCategory
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

class RatingServiceTest {
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val ratingHistoryRepository = mock(RatingHistoryRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val service = RatingService(userRatingRepository, ratingHistoryRepository, userService)

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    // Launders a Mockito matcher/captor (platform null) into a non-null type so
    // the Kotlin compiler does not insert a null check at the mocked call site.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun firstRatedGameUpdatesBothSidesAndWritesHistory() {
        val white = user(1)
        val black = user(2)
        val category = GameCategory(GameVariant.CLASSIC, Speed.BLITZ)

        // findByUserIdAndVariantAndSpeed unstubbed -> null -> both sides start
        // from defaults (1500/350/0.06). save() return is ignored by the service.
        given(userRatingRepository.findAllByUserId(1L)).willReturn(emptyList())
        given(userRatingRepository.findAllByUserId(2L)).willReturn(emptyList())

        val settlement = service.settle(white, black, category, scoreWhite = 1.0, gameId = "g1")

        // White won from equal footing: gains, Black loses. Glicko-2 is not zero-sum.
        assertThat(settlement.whiteDelta).isGreaterThan(0)
        assertThat(settlement.blackDelta).isLessThan(0)

        val savedRatings = ArgumentCaptor.forClass(UserRating::class.java)
        verify(userRatingRepository, times(2)).save(nn(savedRatings.capture()))
        assertThat(savedRatings.allValues.map { it.gamesCount }).containsExactly(1, 1)
        assertThat(savedRatings.allValues.map { it.speed }).containsOnly(Speed.BLITZ)

        verify(ratingHistoryRepository, times(2)).save(nn(org.mockito.Mockito.any(RatingHistory::class.java)))
    }

    @Test
    fun headlineRatingRefreshedFromMostPlayedCategory() {
        val white = user(1)
        val black = user(2)
        val category = GameCategory(GameVariant.CLASSIC, Speed.RAPID)

        given(userRatingRepository.findAllByUserId(1L)).willReturn(
            listOf(UserRating(user = white, variant = GameVariant.CLASSIC, speed = Speed.RAPID, rating = 1530.0, gamesCount = 1)),
        )
        given(userRatingRepository.findAllByUserId(2L)).willReturn(
            listOf(UserRating(user = black, variant = GameVariant.CLASSIC, speed = Speed.RAPID, rating = 1470.0, gamesCount = 1)),
        )

        service.settle(white, black, category, scoreWhite = 1.0, gameId = "g2")

        verify(userService).updateHeadlineRating(white, 1530)
        verify(userService).updateHeadlineRating(black, 1470)
    }

    @Test
    fun seedCreatesStandardVariantRowsAtMaxUncertainty() {
        val u = user(1)

        service.seed(u, mapOf(Speed.BLITZ to 1700, Speed.RAPID to 1650), headline = 1700)

        val saved = ArgumentCaptor.forClass(UserRating::class.java)
        verify(userRatingRepository, times(2)).save(nn(saved.capture()))

        val blitzRow = saved.allValues.first { it.speed == Speed.BLITZ }
        assertThat(blitzRow.variant).isEqualTo(GameVariant.CLASSIC)
        assertThat(blitzRow.rating).isEqualTo(1700.0)
        assertThat(blitzRow.rd).isEqualTo(350.0)
        assertThat(blitzRow.volatility).isEqualTo(0.06)
        assertThat(blitzRow.gamesCount).isEqualTo(0)
        assertThat(blitzRow.peak).isEqualTo(1700.0)
        assertThat(blitzRow.lowest).isEqualTo(1700.0)

        verify(userService).updateHeadlineRating(u, 1700)
    }

    @Test
    fun seedHandsBackTheUserWithTheHeadlineInPlace() {
        // A later write in the same flow (the onboarding stamp) must be made
        // from this user, not from the copy the caller still holds with the
        // pre-seed rating -- that copy would merge the old rating back.
        val u = user(1)
        val seeded = user(1)

        given(userService.updateHeadlineRating(u, 1700)).willReturn(seeded)

        assertThat(service.seed(u, mapOf(Speed.BLITZ to 1700), headline = 1700)).isSameAs(seeded)
    }

    @Test
    fun seedNeverOverwritesACategoryThePlayerHasAlreadyEarned() {
        val u = user(1)
        val earned =
            UserRating(
                user = u,
                variant = GameVariant.CLASSIC,
                speed = Speed.BLITZ,
                rating = 1400.0,
                gamesCount = 5,
            )

        given(userRatingRepository.findByUserIdAndVariantAndSpeed(1L, GameVariant.CLASSIC, Speed.BLITZ))
            .willReturn(earned)

        service.seed(u, mapOf(Speed.BLITZ to 1700, Speed.RAPID to 1650), headline = 1700)

        // BLITZ (gamesCount > 0) is preserved; only the untouched RAPID row is seeded.
        val saved = ArgumentCaptor.forClass(UserRating::class.java)
        verify(userRatingRepository, times(1)).save(nn(saved.capture()))
        assertThat(saved.value.speed).isEqualTo(Speed.RAPID)

        verify(userService).updateHeadlineRating(u, 1700)
    }
}
