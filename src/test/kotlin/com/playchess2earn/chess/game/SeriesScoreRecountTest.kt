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
 * The games row's series score is counted in SQL by
 * `GameRepository.recountSeriesScore` (EG-549), under the row's lock, and
 * [SeriesScore] counts it in Kotlin for the head-to-head panel and the
 * synthesized frames. One rule (EG-445), two spellings: this holds the SQL to
 * the Kotlin over every kind of round a series has.
 */
class SeriesScoreRecountTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var ann: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        ann = users.save(User(email = "recount-ann@example.com", nickname = "recountann", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "recount-bob@example.com", nickname = "recountbob", roles = listOf(UserRole.USER)))
    }

    @Test
    fun `the recount counts as SeriesScore does`() {
        // Bob sits white now, ann black.
        val game = game(GAME, white = bob, black = ann, round = 8)

        // Ann's: won as white, and as black once the seats swapped.
        round(game, 1, GameStatus.FINISH, GameSide.WHITE, white = ann, black = bob)
        round(game, 2, GameStatus.RESIGN, GameSide.BLACK, white = bob, black = ann)
        // Bob's: a row an older build wrote with one seat only -- white falls
        // back to the game's white now, bob.
        round(game, 3, GameStatus.TIMEOUT, GameSide.WHITE, white = null, black = ann)
        // Nobody's: a draw, a void that names a side, a win a verdict took out.
        round(game, 4, GameStatus.DRAW, null, white = ann, black = bob)
        round(game, 5, GameStatus.CANCEL, GameSide.WHITE, white = ann, black = bob)
        round(game, 6, GameStatus.FORFEIT, GameSide.WHITE, white = ann, black = bob, annulledBy = 3L)
        // Ann's again, on a forfeit.
        round(game, 7, GameStatus.FORFEIT, GameSide.BLACK, white = bob, black = ann)
        // Nobody's yet: the round being played.
        round(game, 8, GameStatus.PROGRESS, null, white = bob, black = ann)

        // Another series of the same two players counts for its own game only.
        val other = game(OTHER, white = ann, black = bob, round = 1)

        round(other, 1, GameStatus.RESIGN, GameSide.WHITE, white = ann, black = bob)
        settle()

        assertThat(games.lockRow(GAME)).isEqualTo(GAME)
        assertThat(games.recountSeriesScore(GAME, GameStatus.FINISHED)).isEqualTo(1)
        settle()

        val wins = SeriesScore.winsByPlayer(rounds.findAllByGameIdOrderByNumberAsc(GAME).map { it.outcome })

        assertThat(wins).isEqualTo(mapOf(ann.id to 3, bob.id to 1))
        assertThat(games.findSeriesScore(GAME)).isEqualTo(SeriesScoreCounters(white = wins[bob.id]!!, black = wins[ann.id]!!))
        assertThat(games.findSeriesScore(OTHER)).`as`("not recounted").isEqualTo(SeriesScoreCounters(9, 9))
    }

    @Test
    fun `a game with no round decided counts nil for both`() {
        game(GAME, white = ann, black = bob, round = 1).also {
            round(it, 1, GameStatus.PROGRESS, null, white = ann, black = bob)
        }
        settle()

        games.recountSeriesScore(GAME, GameStatus.FINISHED)
        settle()

        assertThat(games.findSeriesScore(GAME)).isEqualTo(SeriesScoreCounters(0, 0))
    }

    @Test
    fun `the lock names the game it holds, and nothing when there is none`() {
        game(GAME, white = ann, black = bob, round = 1)
        settle()

        assertThat(games.lockRow(GAME)).isEqualTo(GAME)
        assertThat(games.lockRow("nosuchgame")).isNull()
    }

    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }

    /** A free game in round [round], [white] and [black] seated as it has them now; its counters read 9–9. */
    private fun game(
        id: String,
        white: User,
        black: User,
        round: Int,
    ): Game {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                time = 600_000,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = ann.nickname,
                type = GameType.PUBLIC,
                creator = ann,
                whitePlayer = white,
                blackPlayer = black,
            ).also { entityManager.persist(it) }

        return Game(
            id = id,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.UNLIMITED,
            status = GameStatus.PROGRESS,
            currentRoundNumber = round,
            whitePlayerNickname = white.nickname,
            blackPlayerNickname = black.nickname,
            whitePlayerScore = 9,
            blackPlayerScore = 9,
        ).also { entityManager.persist(it) }
    }

    private fun round(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide?,
        white: User?,
        black: User?,
        annulledBy: Long? = null,
    ) = entityManager.persist(
        GameRound(game = game, number = number, status = status).also {
            it.winnerSide = winner
            it.whitePlayerId = white?.id
            it.blackPlayerId = black?.id
            it.whitePlayerNickname = white?.nickname
            it.blackPlayerNickname = black?.nickname
            it.annulledByCaseId = annulledBy

            if (!status.isInProgress) it.endedAt = Instant.now()
        },
    )

    private companion object {
        const val GAME = "recount1"
        const val OTHER = "recount2"
    }
}
