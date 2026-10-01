package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The lobby list, walked a page at a time the way the client walks it.
 *
 * `filter` used to end in `ORDER BY l.commission desc` and nothing else, and
 * commission is zero for almost every waiting game. That is no order at all
 * over a paginated query: Postgres was free to put one game on two pages and
 * leave another off both (EG-374). The rank drawn beside each row has been a
 * total order since EG-371; these pin that the list is one too, and that in the
 * default view the two are the same order.
 *
 * The games below tie on everything a viewer can sort by and on the moment they
 * were created, so only the id can tell them apart. Against the engine, not a
 * mock, because what is under test is the ORDER BY Postgres actually receives.
 */
class LobbyRepositoryPagingTest : PostgresRepositoryTest() {
    @Autowired private lateinit var lobby: LobbyRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var zoe: User

    /** What the client asks for unless the viewer narrows it. */
    private val waiting = LobbyFilterDto(status = LobbyGameStatus.WAIT)

    private val sameMoment = Date.from(Instant.parse("2026-10-01T12:00:00Z"))

    @BeforeEach
    fun setUp() {
        zoe =
            users.save(
                User(email = "zoe@example.com", nickname = "zoe", roles = listOf(UserRole.USER)),
            )
    }

    @Test
    fun `newest first, the pages hold every game exactly once`() {
        fiveIndistinguishableGames()

        for (size in 1..2) {
            assertThat(walk(Sort.by(Sort.Order.desc("createdAt")), size))
                .`as`("pages of %d", size)
                .containsExactly("g1", "g2", "g3", "g4", "g5")
        }
    }

    @Test
    fun `by stake, the pages hold every game exactly once`() {
        fiveIndistinguishableGames()

        for (size in 1..2) {
            assertThat(walk(Sort.by(Sort.Order.desc("bet")), size))
                .`as`("pages of %d", size)
                .containsExactly("g1", "g2", "g3", "g4", "g5")
        }
    }

    @Test
    fun `with no sort at all, the pages hold every game exactly once`() {
        // The client sends no sort when the viewer clears the pill, and any other
        // caller may not send one either.
        fiveIndistinguishableGames()

        for (size in 1..2) {
            assertThat(walk(Sort.unsorted(), size))
                .`as`("pages of %d", size)
                .containsExactly("g1", "g2", "g3", "g4", "g5")
        }
    }

    @Test
    fun `in the default view a row's place in the list is its rank`() {
        game("boosted", createdAt = minutesAgo(60), commission = BigDecimal.TEN)
        game("fresh", createdAt = minutesAgo(1))
        // Inserted out of id order, so a scan that keeps the insertion order
        // cannot pass for the tiebreak.
        game("twinB", createdAt = minutesAgo(10))
        game("twinA", createdAt = minutesAgo(10))
        game("stale", createdAt = minutesAgo(30))

        // No sort, and the client's default `newest`: both are the view most
        // people see, and on it the rank beside each row has to count 1, 2, 3
        // straight down the list, across the page breaks.
        for (sort in listOf(Sort.unsorted(), Sort.by(Sort.Order.desc("createdAt")))) {
            for (size in 1..2) {
                assertThat(walk(sort, size).map(::positionOf))
                    .`as`("%s, pages of %d", sort, size)
                    .containsExactly(1, 2, 3, 4, 5)
            }
        }
    }

    @Test
    fun `by reputation, the sort still reaches through the creator`() {
        val max =
            users.save(
                User(email = "max@example.com", nickname = "max", roles = listOf(UserRole.USER), reputation = 95),
            )

        game("z2", createdAt = sameMoment)
        game("m2", createdAt = sameMoment, creator = max)
        game("z1", createdAt = sameMoment)
        game("m1", createdAt = sameMoment, creator = max)

        // Reputation lives on the creator, not the game — a join through the
        // association — and the two of each tie on it.
        for (size in 1..2) {
            assertThat(walk(Sort.by(Sort.Order.desc("creator.reputation")), size))
                .`as`("pages of %d", size)
                .containsExactly("m1", "m2", "z1", "z2")
        }
    }

    @Test
    fun `a property the game does not carry is a bad request, not ignored`() {
        fiveIndistinguishableGames()

        assertThatThrownBy { lobby.filter(PageRequest.of(0, 2, Sort.by("nonsense")), waiting) }
            .isInstanceOfSatisfying(ApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
            }
    }

    // ---------------------------------------------------------------- fixtures

    /** Every page, front to back, one request per page as the client makes them. */
    private fun walk(
        sort: Sort,
        size: Int,
    ): List<String> {
        val pages = lobby.filter(PageRequest.of(0, size, sort), waiting).totalPages

        return (0 until pages).flatMap { page ->
            lobby.filter(PageRequest.of(page, size, sort), waiting).content.map { it.id }
        }
    }

    /** Same creator, stake, commission and creation instant, inserted out of id order. */
    private fun fiveIndistinguishableGames() {
        listOf("g3", "g5", "g1", "g4", "g2").forEach { game(it, createdAt = sameMoment) }
    }

    private fun positionOf(id: String): Int? = lobby.findPosition(id, LobbyGameStatus.WAIT.name)

    private fun minutesAgo(minutes: Int) = Date(sameMoment.time - minutes * 60_000L)

    private fun game(
        id: String,
        createdAt: Date,
        commission: BigDecimal = BigDecimal.ZERO,
        creator: User = zoe,
    ) {
        entityManager.persist(
            LobbyGame(
                id = id,
                bet = BigDecimal.TEN,
                time = 180_000,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = creator.nickname,
                type = GameType.PUBLIC,
                creator = creator,
                status = LobbyGameStatus.WAIT,
                commission = commission,
            ),
        )
        entityManager.flush()

        // `@CreationTimestamp` fills the column on insert, so the instant the
        // order depends on has to be written afterwards.
        entityManager
            .createNativeQuery("UPDATE lobby SET created_at = :stamp WHERE id = :id")
            .setParameter("stamp", createdAt)
            .setParameter("id", id)
            .executeUpdate()

        entityManager.clear()
    }
}
