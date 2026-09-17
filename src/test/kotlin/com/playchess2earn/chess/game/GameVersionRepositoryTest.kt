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
import jakarta.persistence.OptimisticLockException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.orm.ObjectOptimisticLockingFailureException
import java.math.BigDecimal

/**
 * The optimistic lock on a game row, against Postgres.
 *
 * GameService.saveGame copies the loaded entity and merges the copy back whole.
 * A copy taken from a snapshot the database had moved past used to overwrite the
 * newer columns silently — the analysis write-back over a board that had moved
 * (44b8ce3), and every stale second-level-cache hit on the other replica. With
 * @Version that write is refused.
 *
 * Nothing else in the suite drives a real merge: every GameService test mocks
 * `self` and the EntityManager, so a copy() that dropped the version would pass
 * all of them and fail on the second save of every game in production. This is
 * the one place the merge branch meets Hibernate.
 */
class GameVersionRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    @BeforeEach
    fun match() {
        val zoe = users.save(User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)))
        val lobby =
            LobbyGame(
                id = "m1",
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = zoe.nickname,
                type = GameType.PUBLIC,
                creator = zoe,
            )

        entityManager.persist(lobby)
        entityManager.persist(
            Game(
                id = "m1",
                lobby = lobby,
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
            ),
        )
        entityManager.flush()
        entityManager.clear()
    }

    @Test
    fun `a new game starts at version zero`() {
        assertThat(entityManager.find(Game::class.java, "m1").version).isEqualTo(0L)
    }

    @Test
    fun `a copy carries the version of the row it was taken from`() {
        val loaded = entityManager.find(Game::class.java, "m1")

        // Round trip 1: a copy of a fresh row writes and bumps.
        entityManager.merge(loaded.copy(status = GameStatus.RESIGN))
        entityManager.flush()
        entityManager.clear()

        val once = entityManager.find(Game::class.java, "m1")

        assertThat(once.version).isEqualTo(1L)
        assertThat(once.status).isEqualTo(GameStatus.RESIGN)

        // Round trip 2: a copy of a MOVED row still writes. This is the line that
        // fails if copy() forgets the version (it would carry 0 against a row at 1).
        entityManager.merge(once.copy(whitePlayerScore = 1))
        entityManager.flush()
        entityManager.clear()

        assertThat(entityManager.find(Game::class.java, "m1").version).isEqualTo(2L)
    }

    @Test
    fun `a second write from the same snapshot is refused`() {
        val loaded = entityManager.find(Game::class.java, "m1")
        // Both copies taken BEFORE the first merge: the merge writes onto the
        // loaded instance itself, so a copy taken afterwards would be current.
        val first = loaded.copy(whitePlayerScore = 1)
        val stale = loaded.copy(blackPlayerScore = 1)

        entityManager.merge(first)
        entityManager.flush()

        assertThatThrownBy {
            entityManager.merge(stale)
            entityManager.flush()
        }.isInstanceOfAny(OptimisticLockException::class.java, ObjectOptimisticLockingFailureException::class.java)
    }

    @Test
    fun `a row another writer moved is refused at flush`() {
        // The cross-replica shape: this context still holds version 0 while the
        // database has moved on. The merge-time check passes (it compares with
        // the managed instance) and the UPDATE ... WHERE version = 0 hits nothing.
        val loaded = entityManager.find(Game::class.java, "m1")

        entityManager.createNativeQuery("update games set version = version + 1 where id = 'm1'").executeUpdate()

        assertThatThrownBy {
            entityManager.merge(loaded.copy(fen = "moved"))
            entityManager.flush()
        }.isInstanceOfAny(OptimisticLockException::class.java, ObjectOptimisticLockingFailureException::class.java)
    }
}
