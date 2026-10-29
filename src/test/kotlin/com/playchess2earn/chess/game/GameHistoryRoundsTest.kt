package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.ANNULLING_CASE
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.CASUAL
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.PRE_V123
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.UNENFORCED
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.money.FairPlayRefund
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import jakarta.persistence.EntityManagerFactory
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.math.BigDecimal
import java.util.Date

/**
 * The game history counts rounds, not games (EG-490): a staked series of four
 * rounds is four boards played for money, not one game with the last round's
 * result. See [StakedSeriesFixture] for what was played.
 */
@TestPropertySource(properties = ["spring.jpa.properties.hibernate.generate_statistics=true"])
class GameHistoryRoundsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var bookmarks: GameBookmarkRepository

    private lateinit var fixture: StakedSeriesFixture
    private lateinit var service: GameHistoryService

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
        service = GameHistoryService(history, refunds, bookmarks)
    }

    @Test
    fun `every finished round is a row of its own, newest first, and a cancelled round is none`() {
        assertThat(rowsOf(fixture.zoe).map { it.id to it.roundNumber }).containsExactly(
            CASUAL to 1,
            UNENFORCED to 1,
            PRE_V123 to 2,
            PRE_V123 to 1,
            SERIES to 4,
            SERIES to 2,
            SERIES to 1,
        )
    }

    @Test
    fun `a round is seen from the seat its player had in it`() {
        val series = rowsOf(fixture.zoe).filter { it.id == SERIES }.associateBy { it.roundNumber }

        assertThat(series.getValue(1).side).isEqualTo(GameSide.WHITE)
        assertThat(series.getValue(1).winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(series.getValue(2).side).isEqualTo(GameSide.BLACK)
        assertThat(series.getValue(4).side).isEqualTo(GameSide.BLACK)
        assertThat(series.values.map { it.opponentNickname }).containsOnly(fixture.rook.nickname)
    }

    @Test
    fun `a round says which round of how many it is, and whether a verdict annulled it`() {
        val rows = rowsOf(fixture.zoe)
        val series = rows.filter { it.id == SERIES }

        assertThat(series.map { it.roundCount }).containsOnly(4)
        assertThat(series.single { it.roundNumber == 4 }.annulled).isTrue()
        assertThat(series.filter { it.roundNumber != 4 }.map { it.annulled }).containsOnly(false)
        assertThat(rows.single { it.id == CASUAL }.roundCount).isEqualTo(1)
    }

    @Test
    fun `a round's rating change is its own, not the match's`() {
        val series = rowsOf(fixture.zoe).filter { it.id == SERIES }.associateBy { it.roundNumber }

        assertThat(series.getValue(1).ratingDelta).isEqualTo(8)
        assertThat(series.getValue(2).ratingDelta).isEqualTo(-1)
        assertThat(series.getValue(4).ratingDelta).isEqualTo(-6)
    }

    @Test
    fun `an escrowed game's rounds add up to what the ledger moved, round by round`() {
        val zoe = rowsOf(fixture.zoe)
        val rook = rowsOf(fixture.rook)

        assertThat(
            moneyOf(zoe, SERIES),
        ).usingElementComparator(BigDecimal::compareTo).containsExactly(BigDecimal("9.50"), BigDecimal.ZERO, BigDecimal("-10"))
        // Before V123 the first round kept no record; the ledger still says what it moved.
        assertThat(moneyOf(zoe, PRE_V123)).usingElementComparator(BigDecimal::compareTo).containsExactly(BigDecimal("-5"), BigDecimal.ZERO)
        assertThat(
            moneyOf(rook, PRE_V123),
        ).usingElementComparator(BigDecimal::compareTo).containsExactly(BigDecimal("4.75"), BigDecimal.ZERO)

        listOf(fixture.zoe, fixture.rook).forEach { player ->
            val rows = rowsOf(player)

            listOf(SERIES, PRE_V123).forEach { game ->
                assertThat(rows.filter { it.id == game }.sumOf { it.money })
                    .describedAs("%s on %s", player.nickname, game)
                    .isEqualByComparingTo(ledgerNet(player, game))
            }
        }
    }

    @Test
    fun `a game the ledger never escrowed counts what it was played for, and a casual one nothing`() {
        assertThat(rowsOf(fixture.zoe).single { it.id == UNENFORCED }.money).isEqualByComparingTo("19.00")
        assertThat(rowsOf(fixture.rook).single { it.id == UNENFORCED }.money).isEqualByComparingTo("-20")
        assertThat(rowsOf(fixture.zoe).single { it.id == CASUAL }.money).isEqualByComparingTo("0")
    }

    @Test
    fun `a round is dated when it ended`() {
        val series = rowsOf(fixture.zoe).filter { it.id == SERIES }.associateBy { it.roundNumber }

        assertThat(series.getValue(1).playedAt).isEqualTo(
            java.time.Instant
                .parse("2026-08-18T10:00:00Z")
                .toEpochMilli(),
        )
        assertThat(series.getValue(4).playedAt).isEqualTo(
            java.time.Instant
                .parse("2026-08-18T11:00:00Z")
                .toEpochMilli(),
        )
    }

    @Test
    fun `a series stays in the history while its next round is being played`() {
        val game = entityManager.find(Game::class.java, SERIES)

        entityManager.persist(
            GameRound(
                game = game,
                number = 5,
                status = GameStatus.PROGRESS,
                whitePlayerId = fixture.zoe.id,
                blackPlayerId = fixture.rook.id,
            ),
        )
        entityManager
            .createNativeQuery("update games set status = 'PROGRESS', current_round_number = 5 where id = ?1")
            .setParameter(1, SERIES)
            .executeUpdate()
        entityManager.clear()

        assertThat(rowsOf(fixture.zoe).filter { it.id == SERIES }.map { it.roundNumber }).containsExactly(4, 2, 1)
    }

    @Test
    fun `a refund lands on the round its case named, and an older one on the latest settled round`() {
        refund(caseId = ANNULLING_CASE, gameId = SERIES, round = 4, amount = "10.50")
        refund(caseId = 78, gameId = PRE_V123, round = null, amount = "5.25")

        val rows = rowsOf(fixture.zoe)
        val series = rows.filter { it.id == SERIES }.associateBy { it.roundNumber }

        assertThat(series.getValue(4).fairPlayRefund).isEqualByComparingTo("10.50")
        assertThat(series.getValue(4).fairPlayCaseId).isEqualTo(ANNULLING_CASE)
        // When the refund landed, for the card to say so (EG-578).
        assertThat(series.getValue(4).fairPlayRefundPaidAt).isEqualTo(PAID_AT.time)
        assertThat(series.getValue(1).fairPlayRefund).isNull()
        assertThat(series.getValue(1).fairPlayRefundPaidAt).isNull()
        // PRE_V123 has one settled round on record — none — so the latest round takes it.
        assertThat(rows.filter { it.id == PRE_V123 }.associate { it.roundNumber to it.fairPlayRefund })
            .containsEntry(2, BigDecimal("5.25"))
            .containsEntry(1, null)
    }

    /**
     * Three since EG-655, not two: the rounds, their refunds, and which of
     * their games the reader bookmarked. The number that matters is that it
     * does not grow with the rounds — seven rounds cost the same three
     * statements as one would.
     */
    @Test
    fun `the whole history is three statements, however many rounds it holds`() {
        refund(caseId = ANNULLING_CASE, gameId = SERIES, round = 4, amount = "10.50")

        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics

        statistics.clear()

        val rows = service.history(fixture.zoe.id!!)

        assertThat(rows).hasSize(7)
        assertThat(statistics.prepareStatementCount).isEqualTo(3)
    }

    @Test
    fun `a player with no rounds costs one statement`() {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics

        statistics.clear()

        assertThat(service.history(Long.MAX_VALUE)).isEmpty()
        assertThat(statistics.prepareStatementCount).isEqualTo(1)
    }

    private fun rowsOf(player: User): List<GameHistoryDto> = service.history(player.id!!)

    private fun moneyOf(
        rows: List<GameHistoryDto>,
        gameId: String,
    ): List<BigDecimal> = rows.filter { it.id == gameId }.sortedBy { it.roundNumber }.map { it.money }

    private fun ledgerNet(
        player: User,
        gameId: String,
    ): BigDecimal =
        entityManager
            .createNativeQuery(
                """
                select coalesce(sum(amount), 0) from balance_transactions
                where user_id = ?1 and reference_type = 'LobbyGame' and reference_id = ?2
                  and type in ('GAME_WIN', 'GAME_LOSS')
                """,
            ).setParameter(1, player.id)
            .setParameter(2, gameId)
            .singleResult as BigDecimal

    private fun refund(
        caseId: Long,
        gameId: String,
        round: Int?,
        amount: String,
    ) {
        entityManager.persist(
            FairPlayRefund(
                caseId = caseId,
                gameId = gameId,
                roundNumber = round,
                victim = entityManager.find(User::class.java, fixture.zoe.id),
                offenderUserId = fixture.rook.id!!,
                stakeAmount = BigDecimal("10"),
                feeAmount = BigDecimal("0.50"),
                refundedAmount = BigDecimal(amount),
                clawedBackAmount = BigDecimal.ZERO,
                platformCoveredAmount = BigDecimal(amount),
                paidAt = PAID_AT,
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }

    private companion object {
        /** When every refund here was paid. */
        val PAID_AT = Date(1_756_000_000_000)
    }
}
