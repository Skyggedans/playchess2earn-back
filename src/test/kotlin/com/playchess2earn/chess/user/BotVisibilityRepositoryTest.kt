package com.playchess2earn.chess.user

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.player.PlayerFilter
import com.playchess2earn.chess.player.PlayerSpecifications
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal

/**
 * The bots (EG-882) are the other way round from the deploy canary: their
 * games are meant to be seen — the owner wants the Watch page alive — but a
 * bot is not a player, so it never sits in the players catalog, its total or
 * the profile sitemap.
 */
class BotVisibilityRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User
    private lateinit var rookie: User
    private lateinit var knight: User
    private lateinit var master: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe", UserRole.USER))
        rookie = users.save(user("bot_rookie", UserRole.USER, UserRole.BOT))
        knight = users.save(user("bot_knight", UserRole.USER, UserRole.BOT))
        master = users.save(user("bot_master", UserRole.USER, UserRole.BOT))

        running("human", zoe, rookie)
        running("showcase", knight, master)
    }

    @Test
    fun `the live feed lists the bot games`() {
        val live = games.findTopRunning(GameStatus.entries.filter { it.isInProgress }, PageRequest.of(0, 10))

        assertThat(live.map { it.id }).containsExactlyInAnyOrder("human", "showcase")
    }

    @Test
    fun `the board count counts the bot games`() {
        assertThat(games.countRunning(GameStatus.entries.filter { it.isInProgress })).isEqualTo(2)
    }

    @Test
    fun `the players catalog leaves the bots out`() {
        val listed =
            users
                .findAll(PlayerSpecifications.matching(filter(), emptySet(), emptySet(), emptySet()), PageRequest.of(0, 20))
                .content
                .map { it.nickname }

        assertThat(listed).containsExactly("zugzwang_zoe")
    }

    @Test
    fun `the players total and the profile sitemap leave the bots out`() {
        assertThat(users.countVisible()).isEqualTo(1)
        assertThat(users.findVisibleNicknames(PageRequest.of(0, 20))).containsExactly("zugzwang_zoe")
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

    private fun running(
        gameId: String,
        white: User,
        black: User,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = BigDecimal.ZERO,
                time = 180_000,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = white.nickname,
                type = GameType.CHALLENGE,
                creator = white,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white.nickname,
                blackPlayerNickname = black.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }

    private fun filter() =
        PlayerFilter(
            ratingMin = null,
            ratingMax = null,
            country = null,
            search = null,
            playing = false,
            online = false,
            idle = false,
            titles = emptyList(),
            speeds = emptyList(),
            stakes = emptyList(),
            categoryVariant = null,
            categorySpeed = null,
        )
}
