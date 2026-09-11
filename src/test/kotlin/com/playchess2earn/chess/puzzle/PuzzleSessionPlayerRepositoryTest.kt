package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.Hibernate
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal

/**
 * The batch seat query behind the hub's live strip.
 *
 * It is a fetch join over two associations with an `IN` list, executed here
 * against Postgres so that the entities it hands back are whole: the strip
 * runs inside a read-only transaction and dereferences `user` and `session`
 * on every row, which is fine only if both were fetched with the row.
 */
class PuzzleSessionPlayerRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var players: PuzzleSessionPlayerRepository

    @Autowired private lateinit var sessions: PuzzleSessionRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var ann: User
    private lateinit var bob: User
    private lateinit var cid: User

    @BeforeEach
    fun setUp() {
        ann = users.save(user("ann"))
        bob = users.save(user("bob"))
        cid = users.save(user("cid"))
    }

    @Test
    fun `every seat at every asked table comes back, grouped by table and ordered by seat`() {
        val race = table("race1", PuzzleMode.RACE, seats = 6)
        val duel = table("duel1", PuzzleMode.DUEL, seats = 2)

        seat(race, bob, seat = 1)
        seat(race, ann, seat = 0)
        seat(duel, cid, seat = 0)
        // Not asked for: must not appear.
        seat(table("other", PuzzleMode.DUEL, seats = 2), ann, seat = 0)

        entityManager.flush()
        entityManager.clear()

        val rows = players.findBySessionIdIn(listOf("race1", "duel1"))

        assertThat(rows.map { it.session.id to it.user.nickname })
            .containsExactly("duel1" to "cid", "race1" to "ann", "race1" to "bob")
    }

    @Test
    fun `the user and the session are fetched with the row, not lazily`() {
        val duel = table("duel1", PuzzleMode.DUEL, seats = 2)

        seat(duel, ann, seat = 0)
        entityManager.flush()
        entityManager.clear()

        val row = players.findBySessionIdIn(setOf("duel1")).single()

        assertThat(Hibernate.isInitialized(row.user)).isTrue()
        assertThat(Hibernate.isInitialized(row.session)).isTrue()
    }

    @Test
    fun `a table nobody sits at yields no rows`() {
        table("empty", PuzzleMode.DUEL, seats = 2)

        assertThat(players.findBySessionIdIn(listOf("empty"))).isEmpty()
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun table(
        id: String,
        mode: PuzzleMode,
        seats: Int,
    ) = sessions.save(
        PuzzleSession(
            id = id,
            mode = mode,
            status = PuzzleSessionStatus.MATCHING,
            stake = BigDecimal("5"),
            pot = BigDecimal("5").multiply(BigDecimal(seats)),
            seats = seats,
        ),
    )

    private fun seat(
        session: PuzzleSession,
        user: User,
        seat: Int,
    ) = players.save(PuzzleSessionPlayer(session = session, user = user, seat = seat))
}
