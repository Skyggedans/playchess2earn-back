package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The weekly digest's "your upcoming tournaments" (EG-765): the events a
 * player is still entered in that start inside the window, soonest first.
 */
class UpcomingTournamentRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var tournaments: TournamentRepository

    @Autowired private lateinit var players: TournamentPlayerRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var organizer: User
    private lateinit var zoe: User

    private val from: Instant = Instant.parse("2026-11-16T08:00:00Z")
    private val to: Instant = from.plus(Duration.ofDays(7))

    private val service by lazy { UpcomingTournamentService(players) }

    @BeforeEach
    fun setUp() {
        organizer = users.save(user("organizer"))
        zoe = users.save(user("zoe"))
    }

    @Test
    fun `an entered event starting inside the window comes back with its name, start and prize fund`() {
        val friday = enter("friday", startsAt = from.plus(Duration.ofDays(4)), prizeFund = BigDecimal("250"))

        val upcoming = service.upcomingFor(zoe.id!!, from, to, limit = 5).single()

        assertThat(upcoming.id).isEqualTo(friday.id)
        assertThat(upcoming.name).isEqualTo("friday")
        assertThat(upcoming.startsAt).isEqualTo(friday.startsAt)
        assertThat(upcoming.prizeFund).isEqualByComparingTo("250")
    }

    @Test
    fun `events come back soonest first and no more than the limit`() {
        enter("third", startsAt = from.plus(Duration.ofDays(3)))
        enter("first", startsAt = from.plus(Duration.ofHours(1)))
        enter("second", startsAt = from.plus(Duration.ofDays(2)))

        assertThat(service.upcomingFor(zoe.id!!, from, to, limit = 2).map { it.name })
            .containsExactly("first", "second")
    }

    @Test
    fun `an event outside the window, withdrawn from or no longer scheduled is not upcoming`() {
        enter("past", startsAt = from.minus(Duration.ofHours(1)))
        enter("next-month", startsAt = to.plus(Duration.ofDays(20)))
        enter("withdrawn", startsAt = from.plus(Duration.ofDays(1)), playerStatus = TournamentPlayerStatus.WITHDRAWN)
        enter("cancelled", startsAt = from.plus(Duration.ofDays(1)), status = TournamentStatus.CANCELED)

        assertThat(service.upcomingFor(zoe.id!!, from, to, limit = 5)).isEmpty()
    }

    @Test
    fun `an event somebody else entered is not this player's`() {
        val rook = users.save(user("rook"))

        enter("theirs", startsAt = from.plus(Duration.ofDays(1)), who = rook)

        assertThat(service.upcomingFor(zoe.id!!, from, to, limit = 5)).isEmpty()
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("LongParameterList")
    private fun enter(
        name: String,
        startsAt: Instant,
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        playerStatus: TournamentPlayerStatus = TournamentPlayerStatus.REGISTERED,
        prizeFund: BigDecimal = BigDecimal.ZERO,
        who: User = zoe,
    ): Tournament {
        val tournament =
            tournaments.saveAndFlush(
                Tournament(
                    name = name,
                    slug = "$name-slug",
                    status = status,
                    organizer = organizer,
                    startsAt = startsAt,
                    endsAt = startsAt.plus(Duration.ofHours(1)),
                    durationMins = 60,
                    prizeFund = prizeFund,
                ),
            )

        players.saveAndFlush(TournamentPlayer(tournament = tournament, user = who, status = playerStatus))
        entityManager.clear()

        return tournament
    }

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )
}
