package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.CaptureBoard
import com.playchess2earn.chess.game.CaptureLookPort
import com.playchess2earn.chess.game.GameCaptureService
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameType
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions

/**
 * The capture monitor (GR-PRES-17, EG-639): every live Full board outside
 * tournaments is looked at every pass, and each seat is armed or stood down
 * from what its room shows. A board the rule cannot be applied to has every
 * lapse stood down, and one board that fails never stops the others.
 */
class CaptureMonitorServiceTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val look = mock(CaptureLookPort::class.java)
    private val gameCapture = mock(GameCaptureService::class.java)

    private val monitor = monitor(AntiCheatProperties())

    /** Round 1 of g1: player 7 white, player 8 black. */
    private val g1 = CaptureBoard(gameId = "g1", roundNumber = 1, whiteUserId = 7L, blackUserId = 8L)

    /** Round 2 of g2, after the rematch swapped the seats. */
    private val g2 = CaptureBoard(gameId = "g2", roundNumber = 2, whiteUserId = 10L, blackUserId = 9L)

    private val inProgress = GameStatus.entries.filter { it.isInProgress }

    private fun monitor(antiCheat: AntiCheatProperties) =
        CaptureMonitorService(
            gameRepository = gameRepository,
            look = look,
            gameCapture = gameCapture,
            antiCheat = antiCheat,
        )

    private fun <T> nn(value: T?): T = value as T

    private fun watched(vararg boards: CaptureBoard) {
        given(gameRepository.findCaptureBoards(inProgress, GameType.TOURNAMENT)).willReturn(boards.toList())
    }

    private fun verifyObserved(
        gameId: String,
        side: GameSide,
        lapsed: Boolean,
    ) {
        verify(gameCapture).observe(nn(eq(gameId)), nn(eq(side)), eq(lapsed), anyLong())
    }

    @Test
    fun `every live Full board is looked at and each seat reported`() {
        watched(g1)
        given(look.lapsedSides(g1)).willReturn(setOf(GameSide.WHITE))

        monitor.pollOnce()

        verifyObserved("g1", GameSide.WHITE, lapsed = true)
        verifyObserved("g1", GameSide.BLACK, lapsed = false)
    }

    @Test
    fun `a board that cannot be judged has every lapse stood down`() {
        watched(g1)
        given(look.lapsedSides(g1)).willReturn(null)

        monitor.pollOnce()

        verify(gameCapture).standDown("g1")
        verifyNoMoreInteractions(gameCapture)
    }

    @Test
    fun `one board that fails does not stop the pass`() {
        watched(g1, g2)
        given(look.lapsedSides(g1)).willThrow(IllegalStateException("LiveKit answered nonsense"))
        given(look.lapsedSides(g2)).willReturn(setOf(GameSide.BLACK))

        monitor.pollOnce()

        verifyObserved("g2", GameSide.WHITE, lapsed = false)
        verifyObserved("g2", GameSide.BLACK, lapsed = true)
    }

    @Test
    fun `only live Full boards outside tournaments are asked for`() {
        watched()

        monitor.pollOnce()

        verify(gameRepository).findCaptureBoards(inProgress, GameType.TOURNAMENT)
        verifyNoInteractions(look, gameCapture)
    }

    @Test
    fun `with the anti-cheat switch off nothing is looked at`() {
        watched(g1)
        given(gameRepository.findCaptureBoard("g1", inProgress, GameType.TOURNAMENT)).willReturn(g1)
        val off = monitor(AntiCheatProperties(enabled = false))

        off.pollOnce()
        off.check(g1)
        off.recheckSoon("g1")

        verifyNoInteractions(gameRepository, look, gameCapture)
    }

    @Test
    fun `a recheck looks at that one board`() {
        given(gameRepository.findCaptureBoard("g1", inProgress, GameType.TOURNAMENT)).willReturn(g1)
        given(look.lapsedSides(g1)).willReturn(emptySet())

        monitor.recheckSoon("g1")

        verifyObserved("g1", GameSide.WHITE, lapsed = false)
        verifyObserved("g1", GameSide.BLACK, lapsed = false)
    }

    @Test
    fun `a recheck for a board no longer watched does nothing`() {
        given(gameRepository.findCaptureBoard("g1", inProgress, GameType.TOURNAMENT)).willReturn(null)

        monitor.recheckSoon("g1")

        verifyNoInteractions(look, gameCapture)
    }

    @Test
    fun `a recheck that fails is a WARN line, not an error on the async pool`() {
        given(gameRepository.findCaptureBoard("g1", inProgress, GameType.TOURNAMENT)).willReturn(g1)
        given(look.lapsedSides(g1)).willThrow(IllegalStateException("LiveKit answered nonsense"))

        monitor.recheckSoon("g1")

        verifyNoInteractions(gameCapture)
    }
}
