package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.StakedSeriesFixture
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.FINISHED_NAMES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.PRE_V123
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.UNENFORCED
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.WEEK_START
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * The collusion detectors count boards — rounds — not games (EG-490): a series
 * of "conceded" wins is many wins, each seated as it was played (EG-501). They
 * already read `game_rounds`; this pins them on the same staked series every
 * other read model is held to. See [StakedSeriesFixture].
 */
class CollusionSeriesTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var pairs: CollusionPairRepository

    @Autowired private lateinit var concluded: CollusionRoundRepository

    private lateinit var fixture: StakedSeriesFixture

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
    }

    @Test
    fun `a pair's boards are its staked rounds, and its wins each round's own`() {
        val pair = pairs.findPairs(FINISHED_NAMES, WEEK_START, minBoards = 1, limit = 10).single()

        // Three finished rounds of the series, two of the old one, the unenforced game.
        assertThat(pair.getBoards()).isEqualTo(6)
        assertThat(pair.getDistinctGames()).isEqualTo(3)
        assertThat(pair.getDecisiveBoards()).isEqualTo(5)
        assertThat(pair.getDraws()).isEqualTo(1)
        // Zoe, the lower id, won three of them from both colours.
        assertThat(pair.getLowId()).isEqualTo(fixture.zoe.id)
        assertThat(pair.getLowWins()).isEqualTo(3)
        assertThat(pair.getStakeSum()).isEqualByComparingTo("60")
    }

    @Test
    fun `each player's staked boards are rounds too`() {
        val counts = pairs.findStakedBoardCounts(FINISHED_NAMES, WEEK_START).associate { it.getUserId() to it.getBoards() }

        assertThat(counts).containsEntry(fixture.zoe.id, 6).containsEntry(fixture.rook.id, 6)
    }

    @Test
    fun `a pair's boards are seated as each round was played`() {
        val boards = pairs.findPairBoards(fixture.zoe.id!!, fixture.rook.id!!, FINISHED_NAMES, WEEK_START)
        val series = boards.filter { it.getGameId() == SERIES }.associateBy { it.getRoundNumber() }

        assertThat(series.keys).containsExactlyInAnyOrder(1, 2, 4)
        assertThat(series.getValue(1).getWhitePlayerId()).isEqualTo(fixture.zoe.id)
        assertThat(series.getValue(2).getWhitePlayerId()).isEqualTo(fixture.rook.id)
        assertThat(series.getValue(4).getWhitePlayerId()).isEqualTo(fixture.rook.id)
    }

    @Test
    fun `the money flow sums every round's ledger rows, and nothing the ledger did not move`() {
        val flow = pairs.findNetFlow(listOf(SERIES, PRE_V123, UNENFORCED)).associate { it.getUserId() to it.getNet() }

        assertThat(flow.getValue(fixture.zoe.id!!)).isEqualByComparingTo(BigDecimal("-5.50"))
        assertThat(flow.getValue(fixture.rook.id!!)).isEqualByComparingTo(BigDecimal("4.25"))
    }

    @Test
    fun `the resignation scan judges every conceded round, each from its own seats`() {
        val rounds =
            concluded.findConcludedRounds(
                statuses = listOf(GameStatus.RESIGN.name, GameStatus.DRAW.name),
                since = WEEK_START,
                minBet = BigDecimal.ZERO,
                limit = 50,
            )

        assertThat(rounds.map { it.getGameId() to it.getRoundNumber() })
            .containsExactlyInAnyOrder(SERIES to 1, SERIES to 2, PRE_V123 to 1, UNENFORCED to 1)
        assertThat(rounds.single { it.getGameId() == SERIES && it.getRoundNumber() == 2 }.getWhitePlayerId())
            .isEqualTo(fixture.rook.id)
    }
}
