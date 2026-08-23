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
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal

/**
 * The Watch hub's server-side listing, run against the engine that serves it.
 *
 * The join is the thing worth pinning: writing the rating access inline makes
 * Hibernate emit an INNER JOIN, and a board whose player association has not
 * been set then vanishes from the hub with no error anywhere.
 */
class GameRepositoryLiveFilterTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val running = GameStatus.entries.filter { it.isInProgress }

    private lateinit var strong: User
    private lateinit var weak: User

    @BeforeEach
    fun setUp() {
        strong = users.save(user("kingslayer_x", rating = 2100))
        weak = users.save(user("angryswan732", rating = 1100))
    }

    private fun find(
        variant: GameVariant? = null,
        poolMin: BigDecimal? = null,
        poolMax: BigDecimal? = null,
        ratingMin: Int? = null,
        page: Int = 0,
        size: Int = 24,
    ) = games.findLive(running, variant, poolMin, poolMax, ratingMin, PageRequest.of(page, size))

    @Test
    fun `a board with no players attached is still live`() {
        board("open1", white = null, black = null)

        // The regression: an inline `g.lobby.whitePlayer.rating` inner-joins and
        // this row disappears.
        assertThat(find().content).extracting<String> { it.id }.containsExactly("open1")
    }

    @Test
    fun `a finished board is not live`() {
        board("done1", status = GameStatus.RESIGN)

        assertThat(find().content).isEmpty()
    }

    @Test
    fun `a casual board is not a money board`() {
        board("free1", bet = BigDecimal.ZERO)

        assertThat(find().content).isEmpty()
    }

    @Test
    fun `the variant filter narrows to that variant`() {
        board("c1", variant = GameVariant.CLASSIC)
        board("z1", variant = GameVariant.CRAZY_HOUSE)

        assertThat(find(variant = GameVariant.CRAZY_HOUSE).content)
            .extracting<String> { it.id }
            .containsExactly("z1")
    }

    @Test
    fun `the pool band is the prize, not the stake`() {
        board("small", bet = BigDecimal("20"))
        board("mid", bet = BigDecimal("60"))
        board("big", bet = BigDecimal("500"))

        // 50..200 of prize pool is 25..100 of stake.
        val mid = find(poolMin = BigDecimal("50"), poolMax = BigDecimal("200"))

        assertThat(mid.content).extracting<String> { it.id }.containsExactly("mid")
    }

    @Test
    fun `the rating band averages the two players`() {
        board("strongBoard", white = strong, black = strong)
        // 2100 and 1100 average to 1600 — over 1450, under 1800.
        board("mixedBoard", white = strong, black = weak)

        assertThat(find(ratingMin = 1450).content)
            .extracting<String> { it.id }
            .containsExactlyInAnyOrder("strongBoard", "mixedBoard")
        assertThat(find(ratingMin = 1800).content)
            .extracting<String> { it.id }
            .containsExactly("strongBoard")
    }

    @Test
    fun `boards rank by stake, biggest first`() {
        board("a", bet = BigDecimal("10"))
        board("b", bet = BigDecimal("900"))
        board("c", bet = BigDecimal("100"))

        assertThat(find().content).extracting<String> { it.id }.containsExactly("b", "c", "a")
    }

    @Test
    fun `the count agrees with the page it is counting`() {
        board("a", bet = BigDecimal("10"))
        board("b", bet = BigDecimal("20"))
        board("c", bet = BigDecimal("30"))

        val firstPage = find(size = 2)

        assertThat(firstPage.content).hasSize(2)
        assertThat(firstPage.totalElements).isEqualTo(3)
        assertThat(find(size = 2, page = 1).content).hasSize(1)
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String, rating: Int) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            rating = rating,
        )

    private fun board(
        gameId: String,
        bet: BigDecimal = BigDecimal.TEN,
        variant: GameVariant = GameVariant.CLASSIC,
        status: GameStatus = GameStatus.PROGRESS,
        white: User? = strong,
        black: User? = weak,
    ) {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = bet,
                timeLimit = GameTimeLimit.LIMITED,
                variant = variant,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = strong.nickname,
                type = GameType.PUBLIC,
                // Always set: an open board has no players yet, but somebody made it.
                creator = strong,
            )

        entityManager.persist(lobby)

        entityManager.persist(
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = white?.nickname,
                blackPlayerNickname = black?.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
            ),
        )

        entityManager.flush()
    }
}
