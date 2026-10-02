package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.UNENFORCED
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.RatingQueryService
import com.playchess2earn.chess.rating.UserRatingRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The profile's detailed statistics panel counts rounds (EG-490), each from the
 * seat its player had in it. See [StakedSeriesFixture] for what was played.
 */
class ProfileStatsRoundsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var repository: ProfileStatsRepository

    @Autowired private lateinit var userRatings: UserRatingRepository

    @Autowired private lateinit var ratingHistory: RatingHistoryRepository

    private lateinit var fixture: StakedSeriesFixture
    private lateinit var service: ProfileStatsService

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
        service = ProfileStatsService(repository, RatingQueryService(userRatings, ratingHistory))
    }

    @Test
    fun `games are rounds, and the time is each game's once`() {
        val games = service.statsFor(fixture.zoe.id!!, variant = null, speed = null).games

        assertThat(games.total).isEqualTo(7)
        assertThat(games.rated).isEqualTo(6)
        assertThat(games.casual).isEqualTo(1)
        assertThat(games.timePlayedMs).isEqualTo(1_200_000)
    }

    @Test
    fun `results are each round's, and an annulled round is nobody's`() {
        val zoe = service.statsFor(fixture.zoe.id!!, variant = null, speed = null).results
        val rook = service.statsFor(fixture.rook.id!!, variant = null, speed = null).results

        assertThat(listOf(zoe.wins, zoe.draws, zoe.losses)).containsExactly(4, 1, 1)
        assertThat(listOf(rook.wins, rook.draws, rook.losses)).containsExactly(1, 1, 4)
    }

    @Test
    fun `streaks run over rounds in the order they were played`() {
        // W D A · L W · W · W: the last three rounds are an unbroken run.
        val extremes = service.statsFor(fixture.zoe.id!!, variant = null, speed = null).extremes

        assertThat(extremes.bestWinStreak).isEqualTo(3)
        assertThat(extremes.currentWinStreak).isEqualTo(3)
        assertThat(extremes.bestLossStreak).isEqualTo(1)
        assertThat(extremes.currentLossStreak).isZero()
    }

    @Test
    fun `the best and worst are rounds, by the round's own rating change`() {
        val stats = service.statsFor(fixture.zoe.id!!, variant = null, speed = null)

        assertThat(stats.bestVictories.map { it.gameId to it.ratingDelta }).containsExactly(UNENFORCED to 10, SERIES to 8)
        // The annulled round's −6 is nobody's defeat; the drawn round's −1 stays.
        assertThat(stats.worstDefeats.map { it.gameId to it.ratingDelta }).containsExactly(SERIES to -1)
        assertThat(stats.bestVictories.map { it.opponentNickname }).containsOnly(fixture.rook.nickname)
    }
}
