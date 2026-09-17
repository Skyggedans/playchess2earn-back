package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant

/**
 * The read and the write behind [SeriesScoreBackfillRunner], against Postgres.
 *
 * A resignation or a checkmate never credited its winner (f8fc216 → b2cf112),
 * so every match decided that way reads fewer wins than its rounds show. The
 * rounds are the record; the game's two counters are derived from them.
 */
class SeriesScoreBackfillRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User
    private lateinit var rook: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe"))
        rook = users.save(user("rook_lift"))
    }

    @Test
    fun `a match whose counters disagree with its decisive rounds is found`() {
        match("m1", whiteScore = 0, blackScore = 0)
        board("m1", 1, winner = GameSide.WHITE, status = GameStatus.RESIGN)
        board("m1", 2, winner = null, status = GameStatus.DRAW)
        board("m1", 3, winner = GameSide.BLACK, status = GameStatus.FINISH)

        assertThat(games.findMiscountedSeriesScore(GameStatus.FINISHED)).containsExactly("m1")
    }

    @Test
    fun `a match that already counts right is left alone`() {
        // Timeouts always counted, so most matches are right already.
        match("m1", whiteScore = 1, blackScore = 1)
        board("m1", 1, winner = GameSide.WHITE, status = GameStatus.TIMEOUT)
        board("m1", 2, winner = GameSide.BLACK, status = GameStatus.TIMEOUT)

        assertThat(games.findMiscountedSeriesScore(GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `a match with no round won by resignation or mate is not a candidate`() {
        // Only those two endings ever undercounted; a match without one has
        // nothing to repair, however its counters read — the scan skips it
        // rather than argue with history the rounds do not hold.
        match("m1", whiteScore = 2, blackScore = 1)
        board("m1", 1, winner = GameSide.WHITE, status = GameStatus.TIMEOUT)

        assertThat(games.findMiscountedSeriesScore(GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `a round still being played does not count`() {
        match("m1", whiteScore = 1, blackScore = 0)
        board("m1", 1, winner = GameSide.WHITE, status = GameStatus.RESIGN)
        board("m1", 2, winner = null, status = GameStatus.PROGRESS)

        assertThat(games.findMiscountedSeriesScore(GameStatus.FINISHED)).isEmpty()
    }

    @Test
    fun `the counters are rewritten without touching the played-at date`() {
        match("m1", whiteScore = 0, blackScore = 0)
        val before = entityManager.find(Game::class.java, "m1").updatedAt

        games.updateSeriesScore("m1", white = 2, black = 1)
        entityManager.clear()

        val after = entityManager.find(Game::class.java, "m1")

        assertThat(after.whitePlayerScore).isEqualTo(2)
        assertThat(after.blackPlayerScore).isEqualTo(1)
        // History shows updatedAt as the game's played-at date; a backfill must
        // not move every old game to today.
        assertThat(after.updatedAt).isEqualTo(before)
    }

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun match(
        gameId: String,
        whiteScore: Int,
        blackScore: Int,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeIncrement = 8_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = zoe,
                blackPlayer = rook,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = zoe.nickname,
                blackPlayerNickname = rook.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.FINISH,
                whitePlayerScore = whiteScore,
                blackPlayerScore = blackScore,
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }

    private fun board(
        gameId: String,
        number: Int,
        winner: GameSide?,
        status: GameStatus,
    ) {
        val game = entityManager.find(Game::class.java, gameId)
        val round = GameRound(game = game, number = number, status = status)

        round.winnerSide = winner
        round.endedAt = if (status in GameStatus.FINISHED) Instant.parse("2026-09-0${number}T10:00:00Z") else null

        entityManager.persist(round)
        entityManager.flush()
        entityManager.clear()
    }
}
