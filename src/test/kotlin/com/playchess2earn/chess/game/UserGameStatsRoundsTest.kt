package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.money.FairPlayRefundRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The profile's counters — games completed, games started, time played — count
 * rounds (EG-490), the same rounds the Games tab lists. The same count gates a
 * tournament's minimum games and a moderator's eligibility.
 */
class UserGameStatsRoundsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var bookmarks: GameBookmarkRepository

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    private lateinit var fixture: StakedSeriesFixture

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
    }

    @Test
    fun `every finished round is a game completed, and an aborted one only a game started`() {
        val stats = UserGameStatsAdapter(rounds).statsFor(fixture.zoe.id!!)

        // Seven finished rounds — the annulled one among them — and the abort.
        assertThat(stats.gamesCompleted).isEqualTo(7)
        assertThat(stats.gamesStarted).isEqualTo(8)
    }

    @Test
    fun `time played is each game's once, though it has many rounds`() {
        val stats = UserGameStatsAdapter(rounds).statsFor(fixture.zoe.id!!)

        // series 600 s + pre-V123 300 s + unenforced 200 s + casual 100 s.
        assertThat(stats.timePlayedMs).isEqualTo(1_200_000)
    }

    @Test
    fun `games completed is exactly the history the Games tab lists`() {
        // The profile header and the tab's badge show the first, the tab the second.
        val stats = UserGameStatsAdapter(rounds).statsFor(fixture.rook.id!!)
        val rows = GameHistoryService(history, refunds, bookmarks).history(fixture.rook.id!!)

        assertThat(stats.gamesCompleted).isEqualTo(rows.size)
    }

    @Test
    fun `a series being played still counts the rounds it has finished`() {
        entityManager
            .createNativeQuery("update games set status = 'PROGRESS', current_round_number = 5 where id = ?1")
            .setParameter(1, StakedSeriesFixture.SERIES)
            .executeUpdate()

        assertThat(UserGameStatsAdapter(rounds).statsFor(fixture.zoe.id!!).gamesCompleted).isEqualTo(7)
    }

    @Test
    fun `a player with no rounds has played nothing`() {
        val stats = UserGameStatsAdapter(rounds).statsFor(Long.MAX_VALUE)

        assertThat(stats.gamesCompleted).isZero()
        assertThat(stats.gamesStarted).isZero()
        assertThat(stats.timePlayedMs).isZero()
    }
}
