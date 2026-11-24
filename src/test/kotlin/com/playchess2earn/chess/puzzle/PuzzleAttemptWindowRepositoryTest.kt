package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.time.Instant

/**
 * The rolling window the puzzle fair-play score reads (EG-818), run against
 * Postgres: paid, settled attempts of one player, newest first — and never a
 * free daily attempt, whose solution is public anyway.
 */
class PuzzleAttemptWindowRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var attempts: PuzzleAttemptRepository

    @Autowired private lateinit var players: PuzzleSessionPlayerRepository

    @Autowired private lateinit var sessions: PuzzleSessionRepository

    @Autowired private lateinit var puzzles: PuzzleRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var ann: User
    private lateinit var bob: User
    private lateinit var puzzle: Puzzle

    private val now = Instant.now()

    @BeforeEach
    fun setUp() {
        ann = users.save(User(email = "ann@example.com", nickname = "ann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER)))
        puzzle =
            puzzles.save(
                Puzzle(
                    lichessId = "w0001",
                    fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
                    solutionUci = "a1a8",
                    plyCount = 1,
                    rating = 1500,
                    ratingDev = 80,
                    sortKey = 0.3,
                ),
            )
    }

    @Test
    fun `only the player's paid settled attempts come back, newest first`() {
        val rush = seat("rush", PuzzleMode.RUSH, ann)
        val duel = seat("duel", PuzzleMode.DUEL, ann)
        val free = seat("free", PuzzleMode.FREE, ann)
        val other = seat("other", PuzzleMode.RUSH, bob)

        attempt(rush, ann, 0, PuzzleAttemptResult.SOLVED, settledAt = now.minusSeconds(300))
        attempt(duel, ann, 0, PuzzleAttemptResult.FAILED, settledAt = now.minusSeconds(100))
        attempt(rush, ann, 1, PuzzleAttemptResult.PENDING, settledAt = null)
        attempt(free, ann, 0, PuzzleAttemptResult.SOLVED, settledAt = now.minusSeconds(50))
        attempt(other, bob, 0, PuzzleAttemptResult.SOLVED, settledAt = now.minusSeconds(10))
        // Outside the window.
        attempt(rush, ann, 2, PuzzleAttemptResult.SOLVED, settledAt = now.minusSeconds(86_400L * 90))

        entityManager.flush()
        entityManager.clear()

        val window =
            attempts.findRecentPaidSettled(
                userId = ann.id!!,
                since = now.minusSeconds(86_400L * 30),
                results = PuzzleFairPlayService.SCORED_RESULTS,
                page = PageRequest.of(0, 50),
            )

        assertThat(window.map { it.player.session.id to it.ordinal }).containsExactly("duel" to 0, "rush" to 0)
        assertThat(window.first().puzzle.rating).isEqualTo(1500)
    }

    private fun seat(
        id: String,
        mode: PuzzleMode,
        user: User,
    ): PuzzleSessionPlayer {
        val session =
            sessions.save(
                PuzzleSession(
                    id = id,
                    mode = mode,
                    status = PuzzleSessionStatus.SETTLED,
                    stake = if (mode == PuzzleMode.FREE) BigDecimal.ZERO else BigDecimal("5"),
                ),
            )

        return players.save(PuzzleSessionPlayer(session = session, user = user))
    }

    private fun attempt(
        player: PuzzleSessionPlayer,
        user: User,
        ordinal: Int,
        result: PuzzleAttemptResult,
        settledAt: Instant?,
    ) = attempts.save(
        PuzzleAttempt(
            player = player,
            puzzle = puzzle,
            user = user,
            ordinal = ordinal,
            result = result,
            servedAt = (settledAt ?: now).minusSeconds(30),
            settledAt = settledAt,
            elapsedMs = 30_000,
        ),
    )
}
