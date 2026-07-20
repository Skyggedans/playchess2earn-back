package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.rating.UserRating
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.referral.ReferralRepository
import com.playchess2earn.chess.reputation.ReputationEvent
import com.playchess2earn.chess.reputation.ReputationEventRepository
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tribunal.TribunalModeratorService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*


class TrophyComputerTest {

    private val metricsRepository = mock(TrophyMetricsRepository::class.java)
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val friendRepository = mock(FriendRepository::class.java)
    private val referralRepository = mock(ReferralRepository::class.java)
    private val reputationEventRepository = mock(ReputationEventRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)

    private val computer = TrophyComputer(
        metricsRepository = metricsRepository,
        userRatingRepository = userRatingRepository,
        friendRepository = friendRepository,
        referralRepository = referralRepository,
        reputationEventRepository = reputationEventRepository,
        moderatorService = moderatorService,
    )

    private val user = user(7)

    private fun user(id: Long, createdDaysAgo: Long = 100) = User(
        id = id,
        email = "u$id@example.com",
        nickname = "u$id",
        roles = listOf(UserRole.USER),
    ).apply {
        createdAt = Date.from(Instant.now().minus(createdDaysAgo, ChronoUnit.DAYS))
    }

    private fun rating(variant: GameVariant, peak: Double, gamesCount: Int) = UserRating(
        user = user,
        variant = variant,
        speed = Speed.BLITZ,
        peak = peak,
        gamesCount = gamesCount,
    )

    @Test
    fun climberTakesTheBestPeakAcrossCategories() {
        given(userRatingRepository.findAllByUserId(7)).willReturn(
            listOf(
                rating(GameVariant.CLASSIC, peak = 1684.4, gamesCount = 40),
                rating(GameVariant.ATOMIC, peak = 1520.0, gamesCount = 5),
            ),
        )

        assertThat(computer.measure(user, TrophyKey.CLIMBER).have).isEqualTo(1684)
    }

    @Test
    fun climberIgnoresLaddersTheUserNeverPlayed() {
        // UserRating.peak defaults to 1500 — which is already the bronze target.
        // Counting an unplayed ladder would hand a new account the tier free.
        given(userRatingRepository.findAllByUserId(7)).willReturn(
            listOf(rating(GameVariant.HORDE, peak = 1500.0, gamesCount = 0)),
        )

        assertThat(computer.measure(user, TrophyKey.CLIMBER).have).isZero()
    }

    @Test
    fun climberIsZeroForAUserWithNoRatingsAtAll() {
        given(userRatingRepository.findAllByUserId(7)).willReturn(emptyList())

        assertThat(computer.measure(user, TrophyKey.CLIMBER).have).isZero()
    }

    @Test
    fun allRounderCountsDistinctPlayedVariants() {
        given(userRatingRepository.findAllByUserId(7)).willReturn(
            listOf(
                rating(GameVariant.CLASSIC, peak = 1600.0, gamesCount = 10),
                // Same variant, another speed — one variant, not two.
                rating(GameVariant.CLASSIC, peak = 1550.0, gamesCount = 3),
                rating(GameVariant.ATOMIC, peak = 1520.0, gamesCount = 2),
                rating(GameVariant.HORDE, peak = 1500.0, gamesCount = 0),
            ),
        )

        assertThat(computer.measure(user, TrophyKey.ALL_ROUNDER).have).isEqualTo(2)
    }

    @Test
    fun duoIsZeroWithoutEverQueryingWhenTheUserHasNoFriends() {
        given(friendRepository.findAcceptedFriendIds(7)).willReturn(emptyList())

        assertThat(computer.measure(user, TrophyKey.DUO).have).isZero()

        // Postgres rejects an empty `in ()` as a syntax error, so the guard must
        // stop short of the query rather than pass an empty list.
        verify(metricsRepository, never()).gamesAgainstFriends(anyLong(), anyCollection(), anyCollection())
    }

    @Test
    fun duoCountsGamesAgainstFriends() {
        given(friendRepository.findAcceptedFriendIds(7)).willReturn(listOf(2L, 3L))
        given(metricsRepository.gamesAgainstFriends(eq(7L), eq(listOf(2L, 3L)), anyCollection()))
            .willReturn(138)

        assertThat(computer.measure(user, TrophyKey.DUO).have).isEqualTo(138)
    }

    @Test
    fun rivalryReportsTheOpponentAlongsideTheCount() {
        given(metricsRepository.topRival(eq(7L), anyCollection())).willReturn(
            listOf(rivalRow("qwerty56", 27)),
        )

        val measurement = computer.measure(user, TrophyKey.RIVALRY)

        assertThat(measurement.have).isEqualTo(27)
        assertThat(measurement.rival).isEqualTo("qwerty56")
    }

    @Test
    fun rivalryHasNoRivalWhenTheUserHasPlayedNobody() {
        given(metricsRepository.topRival(eq(7L), anyCollection())).willReturn(emptyList())

        val measurement = computer.measure(user, TrophyKey.RIVALRY)

        assertThat(measurement.have).isZero()
        assertThat(measurement.rival).isNull()
    }

    @Test
    fun cleanHandsCountsFromTheLastPenalty() {
        given(reputationEventRepository.findFirstByUserIdAndDeltaLessThanOrderByCreatedAtDesc(7, 0))
            .willReturn(penalty(daysAgo = 30))

        assertThat(computer.measure(user, TrophyKey.CLEAN_HANDS).have).isEqualTo(30)
    }

    @Test
    fun cleanHandsFallsBackToTheAccountAgeForANeverPenalisedUser() {
        given(reputationEventRepository.findFirstByUserIdAndDeltaLessThanOrderByCreatedAtDesc(7, 0))
            .willReturn(null)

        assertThat(computer.measure(user, TrophyKey.CLEAN_HANDS).have).isEqualTo(100)
    }

    @Test
    fun jurorIsLockedForANonModerator() {
        given(moderatorService.isModerator(7)).willReturn(false)

        val measurement = computer.measure(user, TrophyKey.JUROR)

        assertThat(measurement.lock).isEqualTo(TrophyLock.MODERATOR_ONLY)
        assertThat(measurement.have).isZero()
    }

    @Test
    fun jurorCreditsCasesOnlyAtOrAboveEightyFivePercentAccuracy() {
        given(moderatorService.isModerator(7)).willReturn(true)
        given(moderatorService.reviewedCount("u7")).willReturn(120)

        given(moderatorService.accuracyPct("u7")).willReturn(84)
        assertThat(computer.measure(user, TrophyKey.JUROR).have).isZero()

        given(moderatorService.accuracyPct("u7")).willReturn(85)
        assertThat(computer.measure(user, TrophyKey.JUROR).have).isEqualTo(120)

        given(moderatorService.accuracyPct("u7")).willReturn(86)
        assertThat(computer.measure(user, TrophyKey.JUROR).have).isEqualTo(120)
    }

    @Test
    fun jurorTreatsUnknownAccuracyAsFailing() {
        given(moderatorService.isModerator(7)).willReturn(true)
        given(moderatorService.accuracyPct("u7")).willReturn(null)

        assertThat(computer.measure(user, TrophyKey.JUROR).have).isZero()
    }

    @Test
    fun staticallyLockedTrophiesMeasureZeroWithoutTouchingAnything() {
        listOf(
            TrophyKey.GIANT_KILLER,
            TrophyKey.HIGH_ROLLER,
            TrophyKey.COMEBACK,
            TrophyKey.DEBUT,
            TrophyKey.PODIUM,
            TrophyKey.CHAMPION,
        ).forEach { key ->
            assertThat(computer.measure(user, key).have).describedAs("%s", key).isZero()
        }
    }

    @Test
    fun aUserWithNoIdMeasuresZeroRatherThanThrowing() {
        val ghost = User(email = "g@example.com", nickname = "ghost", roles = listOf(UserRole.USER))

        assertThat(computer.measure(ghost, TrophyKey.MARATHON).have).isZero()
    }

    private fun penalty(daysAgo: Long) = ReputationEvent(
        user = user,
        delta = -3,
        reason = "Left a game without resigning",
        source = ReputationSource.AUTO,
    ).apply {
        createdAt = Date.from(Instant.now().minus(daysAgo, ChronoUnit.DAYS))
    }

    private fun rivalRow(nick: String, count: Long) = object : RivalRow {
        override val nickname = nick
        override val games = count
    }

    /** Mockito's eq() typed for Kotlin's non-null params. */
    private fun <T> eq(value: T): T {
        org.mockito.ArgumentMatchers.eq(value)

        return value
    }
}
