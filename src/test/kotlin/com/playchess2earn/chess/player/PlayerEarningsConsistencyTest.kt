package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GamePerformanceRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.WatchHighlightsRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The one test standing between three copies of the same money expression and a
 * screen that disagrees with its own side rail.
 *
 * `player_stats.total_won`, `WatchHighlightsRepository.findTopEarners` and
 * `GamePerformanceRepository.findUserGamesBetween` each carry their own copy of
 * "winner takes the stake less the rake, loser gives up the stake, a draw moves
 * nothing" — the duplication is deliberate (each query needs a different shape
 * around it) and the drift is not. Change one and this fails.
 */
class PlayerEarningsConsistencyTest : PostgresRepositoryTest() {
    @Autowired private lateinit var writeRepository: PlayerStatsWriteRepository

    @Autowired private lateinit var readRepository: PlayerStatsReadRepository

    @Autowired private lateinit var highlights: WatchHighlightsRepository

    @Autowired private lateinit var performance: GamePerformanceRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val finished = GameStatus.FINISHED.map { it.name }
    private val weekStart: Instant = Instant.parse("2026-08-17T00:00:00Z")
    private val weekEnd: Instant = Instant.parse("2026-08-24T00:00:00Z")

    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(catalogUser("zugzwang_zoe"))
        rook = users.save(catalogUser("rook_lift"))
    }

    @Test
    fun `the read model, the hub rail and the performance panel report the same number`() {
        // A win, a loss and a draw, so every arm of the CASE is exercised.
        played("g1", GameSide.WHITE, stake = "100", rake = "5", at = "2026-08-18T10:00:00Z")
        played("g2", GameSide.BLACK, stake = "60", rake = "3", at = "2026-08-19T10:00:00Z")
        played("g3", null, stake = "40", rake = "0", at = "2026-08-20T10:00:00Z")

        writeRepository.refreshAll(finished)
        entityManager.clear()

        val readModel = readRepository.findByUserIdIn(listOf(zoe.id!!)).single().totalWon
        val railProfit = highlights
            .findTopEarners(finished, Date.from(weekStart), 10)
            .single { it.userId == zoe.id }
            .profit
        val panelSum = performance
            .findUserGamesBetween(zoe.id!!, finished, Date.from(weekStart), Date.from(weekEnd))
            .sumOf { it.delta }

        // +95 on the win, -60 on the loss, 0 on the draw.
        assertThat(readModel).isEqualByComparingTo("35")
        assertThat(railProfit).isEqualByComparingTo(readModel)
        assertThat(panelSum).isEqualByComparingTo(readModel)
    }

    @Test
    fun `all three agree that a casual game is worth nothing`() {
        entityManager.board(
            "c1",
            white = zoe,
            black = rook,
            winner = GameSide.WHITE,
            settledAt = Date.from(Instant.parse("2026-08-18T10:00:00Z")),
        )

        writeRepository.refreshAll(finished)
        entityManager.clear()

        assertThat(readRepository.findByUserIdIn(listOf(zoe.id!!)).single().totalWon).isEqualByComparingTo("0")
        assertThat(highlights.findTopEarners(finished, Date.from(weekStart), 10)).isEmpty()
        assertThat(
            performance
                .findUserGamesBetween(zoe.id!!, finished, Date.from(weekStart), Date.from(weekEnd))
                .sumOf { it.delta },
        ).isEqualByComparingTo("0")
    }

    private fun played(
        gameId: String,
        winner: GameSide?,
        stake: String,
        rake: String,
        at: String,
    ) = entityManager.board(
        gameId,
        white = zoe,
        black = rook,
        bet = BigDecimal(stake),
        winner = winner,
        stake = BigDecimal(stake),
        rake = BigDecimal(rake),
        settledAt = Date.from(Instant.parse(at)),
    )
}
