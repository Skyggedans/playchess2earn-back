package com.playchess2earn.chess.game

import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/**
 * The capture monitor's reading of one seat, turned into a lapse the table
 * sees (GR-PRES-17): a seat seen lapsed arms one 30-second deadline, a seat
 * whose capture is back stands it down, and a frame goes out only when either
 * changed something.
 *
 * A seat with a disconnect window arms none: the disconnect window governs.
 */
class GameCaptureServiceTest {
    private val lapses = mock(GameCaptureLapses::class.java)
    private val presence = mock(GamePresenceService::class.java)

    private val service = GameCaptureService(lapses, presence, GameCaptureProperties())

    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `a seat seen lapsed arms a 30 s lapse and tells the table`() {
        given(lapses.arm("g1", GameSide.WHITE, 31_000)).willReturn(true)

        service.observe("g1", GameSide.WHITE, lapsed = true, now = 1_000)

        verify(lapses).arm("g1", GameSide.WHITE, 31_000)
        verify(presence).publishQuietly("g1")
    }

    @Test
    fun `a seat seen lapsed again sends no frame`() {
        given(lapses.arm("g1", GameSide.WHITE, 31_000)).willReturn(false)

        service.observe("g1", GameSide.WHITE, lapsed = true, now = 1_000)

        verify(presence, never()).publishQuietly(anyString())
    }

    @Test
    fun `a seat whose capture came back is stood down and the table told`() {
        given(lapses.disarm("g1", GameSide.WHITE)).willReturn(true)

        service.observe("g1", GameSide.WHITE, lapsed = false, now = 1_000)

        verify(lapses, never()).arm(anyString(), nn(any()), anyLong())
        verify(presence).publishQuietly("g1")
    }

    @Test
    fun `a seat whose capture was never down sends no frame`() {
        given(lapses.disarm("g1", GameSide.WHITE)).willReturn(false)

        service.observe("g1", GameSide.WHITE, lapsed = false, now = 1_000)

        verify(presence, never()).publishQuietly(anyString())
    }

    @Test
    fun `a disconnected seat arms no capture lapse`() {
        given(presence.offlineDeadlines("g1")).willReturn(mapOf(GameSide.WHITE to 61_000L))
        given(lapses.disarm("g1", GameSide.WHITE)).willReturn(true)

        service.observe("g1", GameSide.WHITE, lapsed = true, now = 1_000)

        verify(lapses, never()).arm(anyString(), nn(any()), anyLong())
        verify(lapses).disarm("g1", GameSide.WHITE)
        verify(presence).publishQuietly("g1")
    }

    @Test
    fun `the other seat's disconnect does not excuse this one`() {
        given(presence.offlineDeadlines("g1")).willReturn(mapOf(GameSide.BLACK to 61_000L))
        given(lapses.arm("g1", GameSide.WHITE, 31_000)).willReturn(true)

        service.observe("g1", GameSide.WHITE, lapsed = true, now = 1_000)

        verify(lapses).arm("g1", GameSide.WHITE, 31_000)
    }

    @Test
    fun `standing a game down drops both seats`() {
        given(lapses.disarm("g1", GameSide.WHITE)).willReturn(false)
        given(lapses.disarm("g1", GameSide.BLACK)).willReturn(true)

        service.standDown("g1")

        verify(lapses).disarm("g1", GameSide.WHITE)
        verify(lapses).disarm("g1", GameSide.BLACK)
        verify(presence).publishQuietly("g1")
    }

    @Test
    fun `standing down a game with no lapse sends no frame`() {
        service.standDown("g1")

        verify(lapses).disarm("g1", GameSide.WHITE)
        verify(lapses).disarm("g1", GameSide.BLACK)
        verify(presence, never()).publishQuietly(anyString())
    }
}
