package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.chat.ChatMessage
import com.playchess2earn.chess.chat.ChatMessageType
import com.playchess2earn.chess.game.StakedSeriesFixture
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.FINISHED_NAMES
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.PRE_V123
import com.playchess2earn.chess.game.StakedSeriesFixture.Companion.SERIES
import com.playchess2earn.chess.user.User
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * The trophies count rounds (EG-490), each from the seat its player had in it:
 * a staked series of four rounds is four games toward Marathon, four meetings
 * toward Rivalry. See [StakedSeriesFixture] for what was played.
 */
class TrophyMetricsRoundsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var metrics: TrophyMetricsRepository

    private lateinit var fixture: StakedSeriesFixture

    @BeforeEach
    fun setUp() {
        fixture = StakedSeriesFixture(entityManager).build()
    }

    @Test
    fun `Marathon counts every rated round`() {
        // Three finished rounds of the series, two of the old one, the unenforced game.
        assertThat(metrics.ratedGamesPlayed(fixture.zoe.id!!, FINISHED_NAMES)).isEqualTo(6)
    }

    @Test
    fun `First Cash counts staked rounds won, and an annulled round is not one`() {
        assertThat(metrics.stakedGamesWon(fixture.zoe.id!!, FINISHED_NAMES)).isEqualTo(3)
        // Rook won round 4 on the board; the verdict took it away.
        assertThat(metrics.stakedGamesWon(fixture.rook.id!!, FINISHED_NAMES)).isEqualTo(1)
    }

    @Test
    fun `Streak runs over rated rounds in the order they were played`() {
        // Zoe: W D A · L W · W — the old series and the unenforced game make two.
        assertThat(metrics.longestWinStreak(fixture.zoe.id!!, FINISHED_NAMES)).isEqualTo(2)
        // Rook: L D A · W L · L — the annulled round is no win to extend.
        assertThat(metrics.longestWinStreak(fixture.rook.id!!, FINISHED_NAMES)).isEqualTo(1)
    }

    @Test
    fun `Rivalry and Duo count every round against the same opponent`() {
        val rival = metrics.topRival(fixture.zoe.id!!, FINISHED_NAMES).single()

        assertThat(rival.nickname).isEqualTo(fixture.rook.nickname)
        assertThat(rival.games).isEqualTo(7)
        assertThat(metrics.gamesAgainstFriends(fixture.zoe.id!!, listOf(fixture.rook.id!!), FINISHED_NAMES)).isEqualTo(7)
    }

    @Test
    fun `Night Owl reads the hour each round ended, in UTC`() {
        // The unenforced game ended at 02:30 UTC; every other round in daylight.
        assertThat(metrics.lateNightGames(fixture.zoe.id!!, FINISHED_NAMES)).isEqualTo(1)
    }

    @Test
    fun `Good Sport counts a game once if a round of it was lost, and an annulled loss is none`() {
        say(fixture.rook, SERIES, "gg")
        say(fixture.rook, PRE_V123, "gg")
        say(fixture.zoe, SERIES, "gg")
        say(fixture.zoe, PRE_V123, "good game")

        // Rook lost round 1 of the series and round 2 of the old one.
        assertThat(metrics.goodGamesAfterLoss(fixture.rook.id!!, FINISHED_NAMES)).isEqualTo(2)
        // Zoe lost only round 1 of the old one; her series loss was annulled.
        assertThat(metrics.goodGamesAfterLoss(fixture.zoe.id!!, FINISHED_NAMES)).isEqualTo(1)
    }

    private fun say(
        user: User,
        gameId: String,
        content: String,
    ) {
        entityManager.persist(
            ChatMessage(
                type = ChatMessageType.IN_GAME,
                content = content,
                lobbyGameId = gameId,
                fromUser = entityManager.find(User::class.java, user.id),
            ),
        )
        entityManager.flush()
    }
}
