package com.playchess2earn.chess.game

import com.playchess2earn.chess.rating.RatingQueryService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The half of the panel that SQL is not asked to answer: streaks, games in a
 * row, and where one sitting ends and the next begins.
 *
 * Every case here is a boundary somebody will otherwise get wrong once — the
 * gap exactly on the cut-off, a streak still open at the end of the history, a
 * lone game, an empty history that must produce zeros and not a division by it.
 */
class ProfileStatsServiceTest {

    private val repository = FakeProfileStatsRepository()
    private val ratings = mock(RatingQueryService::class.java)

    private val service = ProfileStatsService(repository, ratings)

    private val userId = 7L
    private val start: Instant = Instant.parse("2026-08-23T09:00:00Z")

    private fun stats() = service.statsFor(userId, variant = null, speed = null)

    // Launders a Mockito matcher (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    /** A round [minutes] after the start of the history. */
    @Suppress("LongParameterList")
    private fun seat(
        id: String,
        minutes: Long,
        winner: GameSide?,
        isWhite: Boolean = true,
        status: GameStatus = GameStatus.RESIGN,
        bet: String = "0",
        type: GameType = GameType.PUBLIC,
        durationMs: Long? = null,
        whiteDelta: Int? = null,
        blackDelta: Int? = null,
        round: Int = 1,
        annulled: Boolean = false,
    ) = ProfileStatsSeat(
        gameId = id,
        roundNumber = round,
        playedAt = Date.from(start.plusSeconds(minutes * 60)),
        side = if (isWhite) GameSide.WHITE else GameSide.BLACK,
        winnerSide = winner,
        annulled = annulled,
        status = status,
        bet = BigDecimal(bet),
        type = type,
        variant = GameVariant.CLASSIC,
        timeLimit = GameTimeLimit.LIMITED,
        timeBase = 300_000,
        timeIncrement = 8_000,
        durationMs = durationMs,
        opponentNickname = "rival",
        ratingDelta = if (isWhite) whiteDelta else blackDelta,
    )

    private fun history(vararg seats: ProfileStatsSeat) {
        repository.seats = seats.toList()
        given(ratings.getRatings(anyLong())).willReturn(emptyList())
        given(ratings.averageOpponentRating(anyLong(), nn(any()))).willReturn(null)
    }

    @Test
    fun `an empty history is zeros, not a division by them`() {
        history()

        val stats = stats()

        assertThat(stats.games.total).isZero()
        assertThat(stats.extremes.bestWinStreak).isZero()
        assertThat(stats.extremes.longestSessionMs).isNull()
        assertThat(stats.extremes.averageSessionMs).isNull()
        assertThat(stats.results.averageOpponentRating).isNull()
    }

    @Test
    fun `the three buckets are disjoint and add up to the total`() {
        history(
            seat("a", 0, GameSide.WHITE, bet = "5"),
            seat("b", 5, GameSide.WHITE, bet = "0", type = GameType.TOURNAMENT),
            seat("c", 10, GameSide.WHITE, bet = "0"),
        )

        val games = stats().games

        // A tournament game is rated, and is counted as a tournament game — not
        // twice, or the percentages beside them would not make a hundred.
        assertThat(games.rated).isEqualTo(1)
        assertThat(games.tournament).isEqualTo(1)
        assertThat(games.casual).isEqualTo(1)
        assertThat(games.rated + games.tournament + games.casual).isEqualTo(games.total)
    }

    @Test
    fun `a forfeit against you is a disconnection, and still a loss`() {
        history(
            seat("f", 0, GameSide.BLACK, status = GameStatus.FORFEIT),
            // The same status, won: their session dropped, not yours.
            seat("w", 5, GameSide.WHITE, status = GameStatus.FORFEIT),
        )

        val results = stats().results

        assertThat(results.disconnects).isEqualTo(1)
        assertThat(results.losses).isEqualTo(1)
        assertThat(results.wins).isEqualTo(1)
    }

    @Test
    fun `the best streak is the longest run, the current one is the open run`() {
        history(
            seat("1", 0, GameSide.WHITE),
            seat("2", 5, GameSide.WHITE),
            seat("3", 10, GameSide.WHITE),
            seat("4", 15, GameSide.BLACK),
            seat("5", 20, GameSide.WHITE),
            seat("6", 25, GameSide.WHITE),
        )

        val extremes = stats().extremes

        assertThat(extremes.bestWinStreak).isEqualTo(3)
        assertThat(extremes.currentWinStreak).isEqualTo(2)
        assertThat(extremes.bestLossStreak).isEqualTo(1)
        assertThat(extremes.currentLossStreak).isZero()
    }

    @Test
    fun `29 minutes apart is the same sitting, 30 is the next one`() {
        history(
            seat("1", 0, GameSide.WHITE),
            seat("2", 29, GameSide.WHITE),
            seat("3", 59, GameSide.WHITE),
        )

        // 0 → 29 is inside the gap, 29 → 59 is exactly on it and therefore out.
        val extremes = stats().extremes

        assertThat(extremes.bestGamesInARow).isEqualTo(2)
        assertThat(extremes.currentGamesInARow).isEqualTo(1)
    }

    @Test
    fun `one game is a session of one game and no elapsed time`() {
        history(seat("only", 0, GameSide.WHITE))

        val extremes = stats().extremes

        assertThat(extremes.bestGamesInARow).isEqualTo(1)
        assertThat(extremes.longestSessionMs).isZero()
        assertThat(extremes.averageSessionMs).isZero()
    }

    @Test
    fun `the longest session is the widest one, the average covers them all`() {
        history(
            // A sitting spanning 20 minutes: two games, 20 apart.
            seat("1", 0, GameSide.WHITE),
            seat("2", 20, GameSide.WHITE),
            // An hour's break, then a sitting spanning 40 — three games with
            // gaps of 25 and 15, both inside the 30-minute cut-off. Two games
            // 40 apart would be two sittings, not one long one.
            seat("3", 80, GameSide.WHITE),
            seat("4", 105, GameSide.WHITE),
            seat("5", 120, GameSide.WHITE),
        )

        val extremes = stats().extremes

        assertThat(extremes.longestSessionMs).isEqualTo(40 * 60_000L)
        assertThat(extremes.averageSessionMs).isEqualTo(30 * 60_000L)
    }

    @Test
    fun `the named games are the biggest movers, and only rated ones move`() {
        history(
            seat("small", 0, GameSide.WHITE, whiteDelta = 3),
            seat("big", 5, GameSide.WHITE, whiteDelta = 21),
            seat("casual", 10, GameSide.WHITE, whiteDelta = 0),
            seat("bad", 15, GameSide.BLACK, whiteDelta = -18),
        )

        val stats = stats()

        assertThat(stats.bestVictories.map { it.gameId }).containsExactly("big", "small")
        assertThat(stats.bestVictories.first().opponentNickname).isEqualTo("rival")
        assertThat(stats.worstDefeats.map { it.gameId }).containsExactly("bad")
    }

    @Test
    fun `the black seat reads its own delta and its own opponent`() {
        history(seat("b", 0, GameSide.BLACK, isWhite = false, whiteDelta = -9, blackDelta = 9))

        val stats = stats()

        assertThat(stats.results.wins).isEqualTo(1)
        assertThat(stats.bestVictories.single().ratingDelta).isEqualTo(9)
        assertThat(stats.bestVictories.single().opponentNickname).isEqualTo("rival")
    }

    @Test
    fun `every round of a series is a game, each with its own result`() {
        // EG-490: a rematch is a new round of the same game, and a game played.
        history(
            seat("s", 0, GameSide.WHITE, round = 1, bet = "10"),
            seat("s", 5, null, isWhite = false, round = 2, bet = "10"),
            seat("s", 10, GameSide.WHITE, isWhite = false, round = 3, bet = "10"),
        )

        val stats = stats()

        assertThat(stats.games.total).isEqualTo(3)
        assertThat(stats.games.rated).isEqualTo(3)
        assertThat(stats.results.wins).isEqualTo(1)
        assertThat(stats.results.draws).isEqualTo(1)
        assertThat(stats.results.losses).isEqualTo(1)
    }

    @Test
    fun `an annulled round is a game played and nobody's result`() {
        // EG-445: a guilty verdict annuls the cheat's round. Not a draw either.
        history(
            seat("s", 0, GameSide.WHITE, round = 1),
            seat("s", 5, GameSide.WHITE, isWhite = false, round = 2, annulled = true, whiteDelta = 6, blackDelta = -6),
            seat("s", 10, GameSide.WHITE, round = 3),
        )

        val stats = stats()

        assertThat(stats.games.total).isEqualTo(3)
        assertThat(stats.results.wins).isEqualTo(2)
        assertThat(stats.results.draws).isZero()
        assertThat(stats.results.losses).isZero()
        // Not a win, so the run of wins either side of it is broken...
        assertThat(stats.extremes.bestWinStreak).isEqualTo(1)
        // ...and not a defeat, so it is not among the worst.
        assertThat(stats.worstDefeats).isEmpty()
    }

    @Test
    fun `a game's time is counted once, however many rounds it had`() {
        // `durationMs` is the game's, across every round, so each seat carries it.
        history(
            seat("s", 0, GameSide.WHITE, round = 1, durationMs = 600_000),
            seat("s", 5, GameSide.WHITE, round = 2, durationMs = 600_000),
            seat("t", 10, GameSide.WHITE, durationMs = 60_000),
        )

        assertThat(stats().games.timePlayedMs).isEqualTo(660_000)
    }

    @Test
    fun `time played is the engaged time the games recorded`() {
        history(
            seat("1", 0, GameSide.WHITE, durationMs = 240_000),
            // Null while a backfill has not reached it: absent, not zero-length.
            seat("2", 5, GameSide.WHITE, durationMs = null),
        )

        assertThat(stats().games.timePlayedMs).isEqualTo(240_000)
    }
}

/** Hands back a fixed history; the query itself is pinned against Postgres. */
private class FakeProfileStatsRepository : ProfileStatsRepository {
    var seats: List<ProfileStatsSeat> = emptyList()

    override fun findSeats(userId: Long, statuses: List<GameStatus>) = seats

    override fun findRoundRows(
        userId: Long,
        statuses: Collection<String>,
    ): List<ProfileStatsRoundRow> = error("the service reads findSeats")
}
