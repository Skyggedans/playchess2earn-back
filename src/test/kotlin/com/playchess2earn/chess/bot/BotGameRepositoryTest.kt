package com.playchess2earn.chess.bot

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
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
import java.util.Date

/**
 * The reads the bots run on (EG-882), against Postgres: whose move is a bot's,
 * which human offers wait on a bot's answer, whether a player still has a bot
 * game on, and how many showcase boards are running per variant.
 */
class BotGameRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User
    private lateinit var rook: User
    private lateinit var knight: User
    private lateinit var master: User

    private val inProgress = GameStatus.entries.filter { it.isInProgress }
    private val longAgo = Date(0)

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe", UserRole.USER))
        rook = users.save(user("rook_lift", UserRole.USER))
        knight = users.save(user("bot_knight", UserRole.USER, UserRole.BOT))
        master = users.save(user("bot_master", UserRole.USER, UserRole.BOT))
    }

    @Test
    fun `a bot's turn is found, a human's is not`() {
        board("botToMove", zoe, knight, side = GameSide.BLACK)
        board("humanToMove", zoe, knight, side = GameSide.WHITE)
        board("showcase", knight, master, side = GameSide.WHITE)
        board("humans", zoe, rook, side = GameSide.BLACK)
        board("over", zoe, knight, side = GameSide.BLACK, status = GameStatus.FINISH)

        assertThat(games.findAwaitingBotMove(BotPlayer.MOVABLE).map { it.id }).containsExactlyInAnyOrder("botToMove", "showcase")
    }

    @Test
    fun `a human's offer to a bot waits on its answer, and the bot's own offer does not`() {
        board("draw", zoe, knight, side = GameSide.WHITE, status = GameStatus.OFFER_DRAW, offerNickname = "zugzwang_zoe")
        board(
            "rematch",
            knight,
            zoe,
            side = GameSide.WHITE,
            status = GameStatus.RESIGN,
            offerNickname = "zugzwang_zoe",
            rematchOffered = true,
        )
        board("humans", zoe, rook, side = GameSide.WHITE, status = GameStatus.OFFER_DRAW, offerNickname = "zugzwang_zoe")
        board("staleName", zoe, knight, side = GameSide.WHITE, status = GameStatus.FINISH, offerNickname = "zugzwang_zoe")

        assertThat(games.findAwaitingBotAnswer(BotPlayer.OFFERS).map { it.id }).containsExactlyInAnyOrder("draw", "rematch")
    }

    @Test
    fun `a player's running bot game is the active one, a finished one is not`() {
        board("old", zoe, knight, side = GameSide.WHITE, status = GameStatus.FINISH)

        assertThat(games.findActiveBotGameId(zoe.id!!, inProgress.map { it.name }, longAgo)).isNull()

        board("live", knight, zoe, side = GameSide.BLACK)

        assertThat(games.findActiveBotGameId(zoe.id!!, inProgress.map { it.name }, longAgo)).isEqualTo("live")
        assertThat(games.findActiveBotGameId(rook.id!!, inProgress.map { it.name }, longAgo)).isNull()
    }

    @Test
    fun `a bot game accepted but not yet started is active while it is fresh`() {
        lobby("opening", zoe, knight)

        assertThat(games.findActiveBotGameId(zoe.id!!, inProgress.map { it.name }, longAgo)).isEqualTo("opening")
        assertThat(games.findActiveBotGameId(zoe.id!!, inProgress.map { it.name }, Date(System.currentTimeMillis() + 60_000))).isNull()
    }

    @Test
    fun `the showcase count is bot against bot, running, per variant`() {
        board("classic1", knight, master, side = GameSide.WHITE)
        board("anti1", master, knight, side = GameSide.WHITE, variant = GameVariant.ANTICHESS)
        board("classicOver", knight, master, side = GameSide.WHITE, status = GameStatus.DRAW)
        board("human", zoe, knight, side = GameSide.WHITE)

        assertThat(games.countLiveBotShowcases(GameVariant.CLASSIC.name, inProgress.map { it.name }, longAgo)).isEqualTo(1)
        assertThat(games.countLiveBotShowcases(GameVariant.ANTICHESS.name, inProgress.map { it.name }, longAgo)).isEqualTo(1)
    }

    private fun user(
        nickname: String,
        vararg roles: UserRole,
    ) = User(
        email = "$nickname@example.com",
        nickname = nickname,
        roles = roles.toList(),
        enabled = true,
    )

    private fun lobby(
        id: String,
        white: User,
        black: User,
        variant: GameVariant = GameVariant.CLASSIC,
    ): LobbyGame {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 180_000,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = variant,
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
        entityManager.flush()

        return lobby
    }

    private fun board(
        id: String,
        white: User,
        black: User,
        side: GameSide,
        status: GameStatus = GameStatus.PROGRESS,
        offerNickname: String? = null,
        rematchOffered: Boolean? = null,
        variant: GameVariant = GameVariant.CLASSIC,
    ) {
        val lobby = lobby(id, white, black, variant)

        entityManager.persist(
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                currentSide = side,
                offerNickname = offerNickname,
                rematchOffered = rematchOffered,
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }
}
