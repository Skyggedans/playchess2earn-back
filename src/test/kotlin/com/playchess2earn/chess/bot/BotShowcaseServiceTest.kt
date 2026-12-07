package com.playchess2earn.chess.bot

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import kotlin.random.Random

/**
 * The showcase (EG-882): bots playing bots, so the Watch page always has
 * something on. It keeps `bots.showcase.classic` classic and
 * `bots.showcase.antichess` antichess games running — two of each unless
 * configured — at blitz and rapid clocks, two different bots to a board, and
 * opens a new one as soon as one ends. Off when `bots.showcase.enabled` is.
 */
class BotShowcaseServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val lobbyService = mock(LobbyService::class.java)
    private val botAccounts = mock(BotAccounts::class.java)

    private fun showcase(properties: BotProperties = BotProperties()) =
        BotShowcaseService(
            properties = properties,
            gameRepository = gameRepository,
            botAccounts = botAccounts,
            lobbyService = lobbyService,
            random = Random(3),
        )

    @BeforeEach
    fun bots() {
        BotLevel.entries.forEach { given(botAccounts.account(it)).willReturn(botUser(it)) }
    }

    @Test
    fun `it opens what is missing of two classic and two antichess games`() {
        running(classic = 1, antichess = 0)

        val opened = showcase().topUp()

        assertThat(opened).isEqualTo(3)
        verifyOpened(GameVariant.CLASSIC, count = 1)
        verifyOpened(GameVariant.ANTICHESS, count = 2)
    }

    @Test
    fun `every showcase board seats two different bots on a blitz or rapid clock`() {
        running(classic = 0, antichess = 0)

        showcase().topUp()

        val white = ArgumentCaptor.forClass(User::class.java)
        val black = ArgumentCaptor.forClass(User::class.java)
        val limit = ArgumentCaptor.forClass(GameTimeLimit::class.java)
        val time = ArgumentCaptor.forClass(Int::class.java)
        val increment = ArgumentCaptor.forClass(Int::class.java)

        verify(lobbyService, times(4)).createBotPairing(
            nn(white.capture()),
            nn(black.capture()),
            nn(any()),
            nn(any()),
            nn(limit.capture()),
            time.capture(),
            increment.capture(),
        )

        assertThat(white.allValues.zip(black.allValues)).allSatisfy { (w, b) ->
            assertThat(w.nickname).isNotEqualTo(b.nickname)
            assertThat(listOf(w, b)).allSatisfy { assertThat(it.nickname).startsWith("bot_") }
        }
        assertThat(limit.allValues).containsOnly(GameTimeLimit.LIMITED)
        assertThat(time.allValues.zip(increment.allValues)).allSatisfy { assertThat(it).isIn(180_000 to 2_000, 300_000 to 3_000) }
    }

    @Test
    fun `nothing is opened while every showcase board is still on`() {
        running(classic = 2, antichess = 2)

        assertThat(showcase().topUp()).isZero()
        verifyNoInteractions(lobbyService)
    }

    @Test
    fun `the counts are configurable`() {
        running(classic = 0, antichess = 0)

        assertThat(showcase(BotProperties(showcase = BotProperties.Showcase(classic = 1, antichess = 0))).topUp()).isEqualTo(1)
    }

    @Test
    fun `switched off, the showcase opens nothing`() {
        running(classic = 0, antichess = 0)

        assertThat(showcase(BotProperties(showcase = BotProperties.Showcase(enabled = false))).topUp()).isZero()
        assertThat(showcase(BotProperties(enabled = false)).topUp()).isZero()
        verifyNoInteractions(lobbyService)
    }

    private fun running(
        classic: Long,
        antichess: Long,
    ) {
        given(gameRepository.countLiveBotShowcases(nn(eq(GameVariant.CLASSIC.name)), anyList(), nn(any()))).willReturn(classic)
        given(gameRepository.countLiveBotShowcases(nn(eq(GameVariant.ANTICHESS.name)), anyList(), nn(any()))).willReturn(antichess)
    }

    private fun verifyOpened(
        variant: GameVariant,
        count: Int,
    ) {
        verify(lobbyService, times(count)).createBotPairing(nn(any()), nn(any()), nn(any()), nn(eq(variant)), nn(any()), anyInt(), anyInt())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
