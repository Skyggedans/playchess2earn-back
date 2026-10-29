package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameBookmarkRepository
import com.playchess2earn.chess.game.GameHistoryRepository
import com.playchess2earn.chess.game.GameHistoryService
import com.playchess2earn.chess.game.GamePerformanceRepository
import com.playchess2earn.chess.game.StakedSeriesFixture
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.CASUAL
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.FINISHED_NAMES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.WEEK_END
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.WEEK_START
import com.playchess2earn.chess.game.WatchHighlightsRepository
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.util.Date

/**
 * Every money read model counts rounds (EG-490) and agrees on what they moved:
 * the catalog's `player_stats`, the two top-earners rails and the performance
 * panel, each against the history's own figures. See [StakedSeriesFixture].
 */
class RoundMoneyReadModelsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var writeRepository: PlayerStatsWriteRepository

    @Autowired private lateinit var readRepository: PlayerStatsReadRepository

    @Autowired private lateinit var highlights: WatchHighlightsRepository

    @Autowired private lateinit var performance: GamePerformanceRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var bookmarks: GameBookmarkRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    private lateinit var fixture: StakedSeriesFixture

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
    }

    @Test
    fun `the catalog counts every round, each with its own result`() {
        writeRepository.refreshAll(FINISHED_NAMES)
        entityManager.clear()

        val zoe = statsOf(fixture.zoe)
        val rook = statsOf(fixture.rook)

        // Seven rounds each; the annulled one is a game and no result.
        assertThat(listOf(zoe.games, zoe.wins, zoe.draws, zoe.losses)).containsExactly(7, 4, 1, 1)
        assertThat(listOf(rook.games, rook.wins, rook.draws, rook.losses)).containsExactly(7, 1, 1, 4)
        assertThat(zoe.winPct).isEqualTo(57)
        assertThat(rook.winPct).isEqualTo(14)
    }

    @Test
    fun `the catalog's form is the last five results, leaving the annulled round out`() {
        writeRepository.refreshAll(FINISHED_NAMES)
        entityManager.clear()

        // Newest first: casual W, unenforced W, pre-V123 W then L, series D — oldest→newest on the wire.
        assertThat(statsOf(fixture.zoe).lastForm).isEqualTo("DLWWW")
        assertThat(statsOf(fixture.rook).lastForm).isEqualTo("DWLLL")
        assertThat(statsOf(fixture.zoe).lastTrend).isEqualTo(10)
    }

    @Test
    fun `the catalog's winnings are what the history says each round moved`() {
        writeRepository.refreshAll(FINISHED_NAMES)
        entityManager.clear()

        assertThat(statsOf(fixture.zoe).totalWon).isEqualByComparingTo("13.50")
        assertThat(statsOf(fixture.rook).totalWon).isEqualByComparingTo("-15.75")
        assertThat(statsOf(fixture.zoe).totalWon).isEqualByComparingTo(historyNet(fixture.zoe))
        assertThat(statsOf(fixture.rook).totalWon).isEqualByComparingTo(historyNet(fixture.rook))
        // Six staked rounds: 10 three times, 5 twice, 20 once.
        assertThat(statsOf(fixture.zoe).avgStake).isEqualByComparingTo("10.00")
    }

    @Test
    fun `refreshing one game's players rebuilds them over every round they played`() {
        writeRepository.refreshForGame(SERIES, FINISHED_NAMES)
        entityManager.clear()

        assertThat(statsOf(fixture.zoe).games).isEqualTo(7)
        assertThat(statsOf(fixture.zoe).totalWon).isEqualByComparingTo("13.50")
        assertThat(statsOf(fixture.rook).totalWon).isEqualByComparingTo("-15.75")
    }

    @Test
    fun `the top earners rail counts staked rounds and their money`() {
        val zoe = highlights.findTopEarners(FINISHED_NAMES, Date.from(WEEK_START), 10).single()

        // Rook is down on the week and off the rail.
        assertThat(zoe.userId).isEqualTo(fixture.zoe.id)
        assertThat(zoe.games).isEqualTo(6)
        assertThat(zoe.wins).isEqualTo(3)
        assertThat(zoe.profit).isEqualByComparingTo("13.50")
    }

    @Test
    fun `the week's earnings agree with the rail, losers included`() {
        val earnings =
            highlights
                .findEarningsBetween(
                    FINISHED_NAMES,
                    Date.from(WEEK_START),
                    Date.from(WEEK_END),
                    listOf(fixture.zoe.id!!, fixture.rook.id!!),
                ).associateBy { it.userId }

        assertThat(earnings.getValue(fixture.zoe.id!!).profit).isEqualByComparingTo("13.50")
        assertThat(earnings.getValue(fixture.rook.id!!).profit).isEqualByComparingTo("-15.75")
        assertThat(earnings.getValue(fixture.rook.id!!).games).isEqualTo(6)
    }

    @Test
    fun `a round outside the rail's window is out, though its game is in`() {
        // From 10:30 on the series' day: round 4 is in, rounds 1 and 2 are not.
        val since = Date.from(java.time.Instant.parse("2026-08-18T10:30:00Z"))
        val rook =
            highlights
                .findEarningsBetween(
                    FINISHED_NAMES,
                    since,
                    Date.from(java.time.Instant.parse("2026-08-18T12:00:00Z")),
                    listOf(fixture.rook.id!!),
                ).single()

        assertThat(rook.games).isEqualTo(1)
        assertThat(rook.profit).isEqualByComparingTo("9.50")
    }

    @Test
    fun `the performance panel reads the same rounds and the same money`() {
        val rows = performance.findUserGamesBetween(fixture.zoe.id!!, FINISHED_NAMES, Date.from(WEEK_START), Date.from(WEEK_END))

        assertThat(rows).hasSize(7)
        assertThat(rows.count { it.won == true }).isEqualTo(4)
        assertThat(rows.count { it.won == false }).isEqualTo(1)
        assertThat(rows.count { it.annulled }).isEqualTo(1)
        assertThat(rows.sumOf { it.delta }).isEqualByComparingTo(historyNet(fixture.zoe))
        // Oldest first, dated when each round ended.
        assertThat(rows.first().playedAt.time).isEqualTo(
            java.time.Instant
                .parse("2026-08-18T10:00:00Z")
                .toEpochMilli(),
        )
    }

    /**
     * A free board's reserves of 0.00, one per player, as every build before
     * EG-528 wrote them (and the history keeps them): the round money rule
     * reads a free board as moving nothing whatever its ledger holds, so no
     * figure moves with them or without them.
     */
    @Test
    fun `a free board's zero reserves, as older builds wrote them, move no figure`() {
        val without = figures()

        listOf(fixture.zoe, fixture.rook).forEach { player ->
            entityManager.persist(
                BalanceTransaction(
                    user = entityManager.find(User::class.java, player.id),
                    type = BalanceTxType.GAME_RESERVE,
                    amount = BigDecimal("0.00"),
                    balanceAfter = BigDecimal.ZERO,
                    referenceType = MoneyService.REF_LOBBY_GAME,
                    referenceId = CASUAL,
                ),
            )
        }
        entityManager.flush()
        entityManager.clear()

        assertThat(figures()).isEqualTo(without)
    }

    /** Every money figure of both players, decimals as plain strings. */
    private fun figures(): List<Any?> {
        writeRepository.refreshAll(FINISHED_NAMES)
        entityManager.clear()

        val players = listOf(fixture.zoe, fixture.rook)
        val catalog =
            players.map(::statsOf).map {
                listOf(it.games, it.wins, it.draws, it.losses, plain(it.totalWon), it.avgStake?.let(::plain))
            }
        val rail =
            highlights
                .findTopEarners(FINISHED_NAMES, Date.from(WEEK_START), 10)
                .map { listOf(it.userId, it.games, it.wins, plain(it.profit)) }
        val panel =
            players.map { player ->
                performance
                    .findUserGamesBetween(player.id!!, FINISHED_NAMES, Date.from(WEEK_START), Date.from(WEEK_END))
                    .map { listOf(it.won, plain(it.delta)) }
            }

        return listOf(catalog, rail, panel, players.map { plain(historyNet(it)) })
    }

    private fun plain(amount: BigDecimal): String = amount.stripTrailingZeros().toPlainString()

    private fun statsOf(user: User): PlayerStats = readRepository.findByUserIdIn(listOf(user.id!!)).single()

    private fun historyNet(user: User): BigDecimal =
        GameHistoryService(history, refunds, bookmarks).history(user.id!!).fold(BigDecimal.ZERO) { sum, row -> sum + row.money }
}
