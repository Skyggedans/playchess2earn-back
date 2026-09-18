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
 * The deploy canary's two accounts play a real game after every release;
 * nobody but the operator should ever see it. These are the public reads a
 * casual game surfaces on — the live feed and its board count, the players
 * catalog and its total, the presence ticker's PLAYING seats, the profile
 * sitemap — each against Postgres, each with a service pair and a real pair
 * side by side.
 */
class ServiceAccountVisibilityRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User
    private lateinit var rook: User
    private lateinit var canaryWhite: User
    private lateinit var canaryBlack: User

    @BeforeEach
    fun setUp() {
        zoe = users.save(user("zugzwang_zoe", UserRole.USER))
        rook = users.save(user("rook_lift", UserRole.USER))
        canaryWhite = users.save(user("canary-white", UserRole.USER, UserRole.SERVICE))
        canaryBlack = users.save(user("canary-black", UserRole.USER, UserRole.SERVICE))

        running("real", zoe, rook)
        running("canary", canaryWhite, canaryBlack)
    }

    @Test
    fun `the live feed lists the real game only`() {
        val live = games.findTopRunning(GameStatus.entries.filter { it.isInProgress }, PageRequest.of(0, 10))

        assertThat(live.map { it.id }).containsExactly("real")
    }

    @Test
    fun `the board count leaves the service game out`() {
        assertThat(games.countRunning(GameStatus.entries.filter { it.isInProgress })).isEqualTo(1)
    }

    @Test
    fun `the presence ticker seats real players only`() {
        val seats = games.findPlayingSeats(GameStatus.entries.filter { it.isInProgress }.map { it.name })

        assertThat(seats.map { it.userId }).containsExactlyInAnyOrder(zoe.id, rook.id)
    }

    @Test
    fun `the players catalog lists real players only`() {
        val listed =
            users
                .findAll(PlayerSpecifications.matching(filter(), emptySet(), emptySet(), emptySet()), PageRequest.of(0, 20))
                .content
                .map { it.nickname }

        assertThat(listed).containsExactlyInAnyOrder("zugzwang_zoe", "rook_lift")
    }

    @Test
    fun `the players total and the profile sitemap count real players only`() {
        assertThat(users.countVisible()).isEqualTo(2)
        assertThat(users.findVisibleNicknames(PageRequest.of(0, 20))).containsExactlyInAnyOrder("zugzwang_zoe", "rook_lift")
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
