package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.PostgresRepositoryTest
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
 * The rank the lobby draws beside every row.
 *
 * `commission` is zero for almost every waiting game, so ranking by it alone
 * left `ROW_NUMBER()` free to number equal rows however the plan happened to
 * read them: the board showed 1, 2, 3, 4, 24, 22, 21 straight down a page.
 * These run against Postgres rather than a mock because the thing under test is
 * the window function's ordering.
 */
class LobbyRepositoryPositionTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobby: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User

    @BeforeEach
    fun setUp() {
        zoe =
            users.save(
                User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)),
            )
    }

    @Test
    fun `a paid bid outranks every unpaid one`() {
        game("old", minutesAgo = 30)
        game("new", minutesAgo = 1)
        game("boosted", minutesAgo = 60, commission = BigDecimal.TEN)

        assertThat(positionOf("boosted")).isEqualTo(1)
    }

    @Test
    fun `games nobody has bid on rank newest first, with no gaps`() {
        game("first", minutesAgo = 3)
        game("second", minutesAgo = 2)
        game("third", minutesAgo = 1)

        // Newest first, because that is the list's own default ordering — so on
        // the view most people see, the numbers and the rows agree.
        assertThat(listOf("third", "second", "first").map(::positionOf))
            .containsExactly(1, 2, 3)
    }

    @Test
    fun `two games created in the same instant still get distinct ranks`() {
        val sameMoment = Date()

        game("a", createdAt = sameMoment)
        game("b", createdAt = sameMoment)

        // The id settles what the timestamp cannot. Without it both rows were
        // numbered by whatever order the scan produced, and two rows could
        // claim the same place.
        assertThat(setOf(positionOf("a"), positionOf("b"))).isEqualTo(setOf(1, 2))
    }

    @Test
    fun `a game that is no longer waiting has no place in the list`() {
        game("waiting", minutesAgo = 1)
        game("gone", minutesAgo = 2, status = LobbyGameStatus.CANCELED)

        assertThat(positionOf("gone")).isNull()
        assertThat(positionOf("waiting")).isEqualTo(1)
    }

    // ---------------------------------------------------------------- fixtures

    private fun positionOf(id: String): Int? = lobby.findPosition(id, LobbyGameStatus.WAIT.name)

    private fun game(
        id: String,
        minutesAgo: Int = 0,
        createdAt: Date? = null,
        commission: BigDecimal = BigDecimal.ZERO,
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
    ) {
        val game =
            LobbyGame(
                id = id,
                bet = BigDecimal.TEN,
                time = 180_000,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
                status = status,
                commission = commission,
            )

        entityManager.persist(game)
        entityManager.flush()

        // `@CreationTimestamp` fills the column on insert, so the age a rank
        // depends on has to be written afterwards.
        val stamp = createdAt ?: Date(System.currentTimeMillis() - minutesAgo * 60_000L)

        entityManager
            .createNativeQuery("UPDATE lobby SET created_at = :stamp WHERE id = :id")
            .setParameter("stamp", stamp)
            .setParameter("id", id)
            .executeUpdate()

        entityManager.clear()
    }
}
