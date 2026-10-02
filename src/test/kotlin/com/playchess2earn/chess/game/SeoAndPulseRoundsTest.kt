package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.fairplay.FairPlayReport
import com.playchess2earn.chess.fairplay.FairPlayReportRepository
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.CASUAL
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.PRE_V123
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.UNENFORCED
import com.playchess2earn.chess.lobby.LobbyRepository
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.time.Instant
import java.util.Date

/**
 * The public faces of a game — its SEO page, the games sitemap and the live
 * pulse's "verified today" — read rounds (EG-490), not the `games` row that
 * only knows the round being played now. See [StakedSeriesFixture].
 */
class SeoAndPulseRoundsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var lobbies: LobbyRepository

    @Autowired private lateinit var reports: FairPlayReportRepository

    private lateinit var fixture: StakedSeriesFixture
    private lateinit var adapter: SeoGameAdapter

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
        adapter = SeoGameAdapter(games, rounds, GameTableService(games, lobbies))
    }

    @Test
    fun `a game's page describes its latest finished round, seated as it was played`() {
        // Round 3 was aborted; round 4 — Rook white, Rook's win — is the last result.
        val summary = adapter.summaryById(SERIES)!!

        assertThat(summary.finished).isTrue()
        assertThat(summary.resultText).isEqualTo("1-0")
        assertThat(summary.whiteNickname).isEqualTo(fixture.rook.nickname)
        assertThat(summary.blackNickname).isEqualTo(fixture.zoe.nickname)
    }

    @Test
    fun `a series in its next round keeps its page and its place in the sitemap`() {
        startNextRound(SERIES)

        val summary = adapter.summaryById(SERIES)!!

        assertThat(summary.finished).isTrue()
        assertThat(summary.resultText).isEqualTo("1-0")
        assertThat(sitemapIds()).contains(SERIES)
    }

    @Test
    fun `a series whose last round was voided stays in the sitemap`() {
        entityManager
            .createNativeQuery("update games set status = 'CANCEL' where id = ?1")
            .setParameter(1, PRE_V123)
            .executeUpdate()

        assertThat(sitemapIds()).contains(PRE_V123)
    }

    @Test
    fun `the sitemap lists the rated games with a finished round, and no casual one`() {
        assertThat(sitemapIds()).containsExactlyInAnyOrder(SERIES, PRE_V123, UNENFORCED)
        assertThat(games.countFinishedRated(GameStatus.FINISHED)).isEqualTo(3)
        assertThat(sitemapIds()).doesNotContain(CASUAL)
    }

    @Test
    fun `verified today counts each round the detector scored, a rematch included`() {
        val today = Instant.parse("2026-08-18T00:00:00Z")

        // Two players' reports on each of two rounds of one game, and one unscored.
        report(SERIES, 1, GameSide.WHITE, risk = 0.1)
        report(SERIES, 1, GameSide.BLACK, risk = 0.2)
        report(SERIES, 2, GameSide.WHITE, risk = 0.1)
        report(SERIES, 2, GameSide.BLACK, risk = 0.3)
        report(SERIES, 4, GameSide.WHITE, risk = null)

        assertThat(reports.countVerifiedGamesSince(Date.from(today))).isEqualTo(2)
    }

    private fun sitemapIds(): List<String> = games.findFinishedRatedIds(GameStatus.FINISHED, PageRequest.of(0, 50))

    private fun startNextRound(gameId: String) {
        val game = entityManager.find(Game::class.java, gameId)

        entityManager.persist(GameRound(game = game, number = 5, status = GameStatus.PROGRESS))
        entityManager
            .createNativeQuery("update games set status = 'PROGRESS', current_round_number = 5 where id = ?1")
            .setParameter(1, gameId)
            .executeUpdate()
        entityManager.clear()
    }

    private fun report(
        gameId: String,
        round: Int,
        side: GameSide,
        risk: Double?,
    ) {
        entityManager.persist(
            FairPlayReport(
                gameId = gameId,
                roundNumber = round,
                side = side,
                nickname = if (side == GameSide.WHITE) "w" else "b",
                variant = GameVariant.CLASSIC,
                speed = Speed.BLITZ,
            ).apply { this.risk = risk },
        )
        entityManager.flush()
    }
}
