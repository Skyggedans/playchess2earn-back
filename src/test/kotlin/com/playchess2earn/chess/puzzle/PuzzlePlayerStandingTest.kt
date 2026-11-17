package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal

/**
 * The duel card names who you are racing: their puzzle rating and their
 * verified title beside the name.
 *
 * Both the REST session and the STOMP scoreboard carry a player, and the
 * client folds the second over the first — so a field one of them forgets is a
 * badge that flickers off on the first broadcast. Each is pinned on both.
 *
 * The rating is the puzzle ladder's, the way the open-seat card shows it, and
 * the title is the verified one only: a tier derived from the chess rating
 * would contradict the puzzle number printed next to it.
 */
class PuzzlePlayerStandingTest {
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val puzzleRatings = mutableMapOf<Long, Int>()

    private val mapper = PuzzleMapper(PuzzleProperties(), ratingService)
    private val broadcaster = PuzzleBroadcaster(mock(ApplicationEventPublisher::class.java), ratingService)

    private val you = user(1, "you", title = null, puzzleRating = 1480)
    private val rival = user(2, "rival", title = "FM", puzzleRating = 1720)

    private val session =
        PuzzleSession(
            id = "d1",
            mode = PuzzleMode.DUEL,
            status = PuzzleSessionStatus.RUNNING,
            stake = BigDecimal("5"),
            pot = BigDecimal("10"),
            seats = 2,
        )

    private val players = listOf(seat(you, 0), seat(rival, 1))

    @BeforeEach
    fun setUp() {
        given(ratingService.ratingsOf(nn(any()))).willAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val ids = invocation.arguments[0] as Collection<Long>?

            (ids ?: emptyList()).associateWith { puzzleRatings.getValue(it) }
        }
    }

    @Test
    fun `the session names each player's puzzle rating`() {
        val dto = mapper.toSessionDto(session, players, you, current = null)

        assertThat(dto.players.map { it.nickname to it.rating })
            .containsExactly("you" to 1480, "rival" to 1720)
    }

    @Test
    fun `the session carries a verified title and nothing for a player without one`() {
        val dto = mapper.toSessionDto(session, players, you, current = null)

        assertThat(dto.players.map { it.nickname to it.title })
            .containsExactly("you" to null, "rival" to "FM")
    }

    @Test
    fun `the scoreboard broadcast carries the same rating and title`() {
        val dto = broadcaster.toStompDto(session, players)

        assertThat(dto.players.map { Triple(it.nickname, it.rating, it.title) })
            .containsExactly(Triple("you", 1480, null), Triple("rival", 1720, "FM"))
    }

    @Test
    fun `a blank stored title is no title`() {
        val blank = user(3, "blank", title = " ", puzzleRating = 1500)
        val dto = broadcaster.toStompDto(session, listOf(seat(blank, 0)))

        assertThat(dto.players.single().title).isNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun seat(
        user: User,
        seat: Int,
    ) = PuzzleSessionPlayer(
        id = seat.toLong() + 1,
        session = session,
        user = user,
        seat = seat,
    )

    private fun user(
        id: Long,
        nickname: String,
        title: String?,
        puzzleRating: Int,
    ): User {
        puzzleRatings[id] = puzzleRating

        return User(
            id = id,
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
            title = title,
            rating = 2400,
        )
    }
}
