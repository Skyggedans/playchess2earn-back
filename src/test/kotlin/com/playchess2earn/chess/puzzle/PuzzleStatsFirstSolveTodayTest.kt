package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.event.PuzzleSolvedEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

/**
 * Whether a solve is the day's first, read through a real persistence context
 * (EG-614).
 *
 * The flag used to be read off the stats row after the save. Saving a copy
 * merges it onto the managed row the service had just loaded, so once a player
 * had a stats row every solve looked like the day's second and the once-a-day
 * sponsor mission (SOLVE_PUZZLE) never moved. The free puzzle writes that row
 * before the player has made a move, so that was every free solve. A mocked
 * repository has no persistence context to merge into and cannot see it, so
 * this runs against Postgres, each call in a fresh context as its own request.
 */
class PuzzleStatsFirstSolveTodayTest : PostgresRepositoryTest() {
    @Autowired private lateinit var stats: PuzzleStatsRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val clock = MutableClock(Instant.parse("2026-10-16T09:00:00Z"))

    /** Every solve the service published, in order. */
    private val published = mutableListOf<PuzzleSolvedEvent>()

    private lateinit var service: PuzzleStatsService
    private lateinit var player: User

    @BeforeEach
    fun setUp() {
        service = PuzzleStatsService(stats, clock, ApplicationEventPublisher { published.add(it as PuzzleSolvedEvent) })
        player = users.save(User(email = "solver@example.com", nickname = "solver", roles = listOf(UserRole.USER)))

        newRequest()
    }

    @Test
    fun `the first solve of the day counts once the player has a stats row`() {
        // Taking the free puzzle is what writes the row, a request earlier.
        service.markFreeTaken(player)
        newRequest()

        solve()

        assertThat(firstToday()).containsExactly(true)
    }

    @Test
    fun `a second solve the same day is not the first`() {
        solve()
        solve()

        assertThat(firstToday()).containsExactly(true, false)
    }

    @Test
    fun `the next day's first solve counts again`() {
        solve()
        clock.advance(Duration.ofDays(1))
        solve()

        assertThat(firstToday()).containsExactly(true, true)
        assertThat(stats.findByUserId(player.id!!)!!.dayStreak).isEqualTo(2)
    }

    @Test
    fun `a player's very first solve, before any stats row exists, counts`() {
        solve()

        assertThat(firstToday()).containsExactly(true)
        assertThat(stats.findByUserId(player.id!!)!!.lastSolvedOn).isEqualTo(LocalDate.parse("2026-10-16"))
    }

    private fun solve() {
        service.recordAttempt(player, isSolved = true)
        newRequest()
    }

    private fun firstToday(): List<Boolean> = published.map { it.isFirstToday }

    /** What one request wrote is flushed, and the next one loads it afresh. */
    private fun newRequest() {
        entityManager.flush()
        entityManager.clear()
    }
}
