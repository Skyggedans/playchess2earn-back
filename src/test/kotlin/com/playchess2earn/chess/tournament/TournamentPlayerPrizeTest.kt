package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * Where a player finished, as `sponsor` reads it before a brand may ask to
 * name them (EG-604), against Postgres.
 *
 * Only a place that paid, on an event that has settled: before settlement
 * `place` and `prize` are still being worked out, and a place with no prize
 * is not a winner a brand may put on a badge.
 */
class TournamentPlayerPrizeTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    private lateinit var service: TournamentQueryService
    private lateinit var winner: User
    private lateinit var organizer: User

    @BeforeEach
    fun setUp() {
        winner = users.save(user("eg604winner"))
        organizer = users.save(user("eg604org"))
        service =
            TournamentQueryService(
                tournaments,
                players,
                mock(TournamentReminderRepository::class.java),
                mock(TournamentPairingRepository::class.java),
                mock(TournamentEntrantResolver::class.java),
                mock(UserRepository::class.java),
                mock(TournamentMapper::class.java),
                mock(TournamentBroadcaster::class.java),
                mock(GameRepository::class.java),
                mock(FollowRepository::class.java),
                mock(GameViewerCountService::class.java),
                mock(TournamentVisitService::class.java),
                mock(UserRatingRepository::class.java),
                mock(RatingHistoryRepository::class.java),
                mock(SponsorBlurbPort::class.java),
            )
    }

    @Test
    fun `a paid place on a settled event is read back with its prize`() {
        val event = event("eg604-settled", settled = true)

        players.saveAndFlush(TournamentPlayer(tournament = event, user = winner, place = 2, prize = BigDecimal("40.00")))

        assertThat(service.prizePlaceOf(event.id, winner.id!!)).isEqualTo(TournamentPlayerPrize(2, BigDecimal("40.00")))
    }

    @Test
    fun `a place that paid nothing is no prize place`() {
        val event = event("eg604-unpaid", settled = true)

        players.saveAndFlush(TournamentPlayer(tournament = event, user = winner, place = 7, prize = BigDecimal.ZERO))

        assertThat(service.prizePlaceOf(event.id, winner.id!!)).isNull()
    }

    @Test
    fun `an event not yet settled has no prize places, whatever its rows say`() {
        val event = event("eg604-running", settled = false)

        players.saveAndFlush(TournamentPlayer(tournament = event, user = winner, place = 1, prize = BigDecimal("90.00")))

        assertThat(service.prizePlaceOf(event.id, winner.id!!)).isNull()
    }

    @Test
    fun `a player with a prize but no place, one who did not enter, and an unknown event have none`() {
        val event = event("eg604-noplace", settled = true)

        players.saveAndFlush(TournamentPlayer(tournament = event, user = winner, place = null, prize = BigDecimal("5.00")))

        assertThat(service.prizePlaceOf(event.id, winner.id!!)).isNull()
        assertThat(service.prizePlaceOf(event.id, organizer.id!!)).isNull()
        assertThat(service.prizePlaceOf("no-such-event", winner.id!!)).isNull()
    }

    private fun event(
        slug: String,
        settled: Boolean,
    ): Tournament {
        val startsAt = Instant.parse("2026-10-10T12:00:00Z")

        return tournaments.saveAndFlush(
            Tournament(
                name = slug,
                slug = slug,
                organizer = organizer,
                startsAt = startsAt,
                endsAt = startsAt.plus(Duration.ofHours(1)),
                durationMins = 60,
                prizeModel = TournamentPrizeModel.FREE,
                status = if (settled) TournamentStatus.COMPLETED else TournamentStatus.RUNNING,
                settledAt = if (settled) startsAt.plus(Duration.ofHours(1)) else null,
            ),
        )
    }

    private fun user(nickname: String) = User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))
}
