package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.trophy.TrophyMetricsRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant

/**
 * A game against a bot (EG-882) is played, and stays in the player's history
 * — marked as a bot game — but it counts for nothing: not games played or
 * time played, not the profile's results, not a trophy's metric, not a
 * head-to-head record. Beating `bot_rookie` a hundred times must earn nothing
 * a game against a person earns.
 */
class BotGamesUncountedRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var trophyMetrics: TrophyMetricsRepository

    @Autowired private lateinit var profileStats: ProfileStatsRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var headToHead: HeadToHeadRepository

    private lateinit var zoe: User
    private lateinit var rook: User
    private lateinit var knight: User

    private val finished = GameStatus.FINISHED.map { it.name }

    @BeforeEach
    fun setUp() {
        zoe = user("zugzwang_zoe", UserRole.USER)
        rook = user("rook_lift", UserRole.USER)
        knight = user("bot_knight", UserRole.USER, UserRole.BOT)

        played("human", zoe, rook, durationMs = 100_000, at = "2026-12-01T10:00:00Z")
        played("bot1", zoe, knight, durationMs = 400_000, at = "2026-12-01T11:00:00Z")
        played("bot2", knight, zoe, durationMs = 400_000, at = "2026-12-01T12:00:00Z")

        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `games and time played count the human game only`() {
        assertThat(rounds.countRoundsOfPlayer(zoe.id!!, GameStatus.FINISHED)).isEqualTo(1)
        assertThat(rounds.countRoundsOfPlayer(zoe.id!!, GameStatus.ENDED)).isEqualTo(1)
        assertThat(rounds.sumPlayedMsOfPlayer(zoe.id!!, GameStatus.FINISHED)).isEqualTo(100_000)
    }

    @Test
    fun `the profile's results and the trophies' metrics leave the bot games out`() {
        assertThat(profileStats.findRoundRows(zoe.id!!, finished).map { it.gameId }).containsExactly("human")
        // Alphabetically bot_knight would come first at two games to one.
        assertThat(trophyMetrics.topRival(zoe.id!!, finished).map { it.nickname }).containsExactly("rook_lift")
    }

    @Test
    fun `the history keeps the bot games, marked as such`() {
        val rows = history.findRoundsOfPlayer(zoe.id!!, finished).associateBy { it.gameId }

        assertThat(rows.keys).containsExactlyInAnyOrder("human", "bot1", "bot2")
        assertThat(rows.getValue("bot1").opponentIsBot).isTrue()
        assertThat(rows.getValue("bot2").opponentIsBot).isTrue()
        assertThat(rows.getValue("human").opponentIsBot).isFalse()
    }

    @Test
    fun `a bot is nobody's head-to-head record`() {
        assertThat(headToHead.findOutcomes(zoe.id!!, knight.id!!, GameStatus.FINISHED)).isEmpty()
        assertThat(headToHead.findOutcomes(zoe.id!!, rook.id!!, GameStatus.FINISHED)).hasSize(1)
    }

    private fun user(
        nickname: String,
        vararg roles: UserRole,
    ): User =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = roles.toList(),
            enabled = true,
        ).also { entityManager.persist(it) }

    private fun played(
        id: String,
        white: User,
        black: User,
        durationMs: Long,
        at: String,
    ) {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeIncrement = 3_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                nicknameToChallenge = black.nickname,
                status = LobbyGameStatus.ACCEPTED,
                type = GameType.CHALLENGE,
                creator = white,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.RESIGN,
                winnerSide = GameSide.WHITE,
                durationMs = durationMs,
            )

        entityManager.persist(game)
        entityManager.flush()
        entityManager.persist(
            GameRound(
                game = game,
                number = 1,
                status = GameStatus.RESIGN,
                winnerSide = GameSide.WHITE,
                whitePlayerId = white.id,
                blackPlayerId = black.id,
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                endedAt = Instant.parse(at),
            ),
        )
    }
}
