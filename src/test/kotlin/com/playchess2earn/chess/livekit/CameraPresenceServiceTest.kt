package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

class CameraPresenceServiceTest {
    private val repository = mock(CameraPresenceRepository::class.java)
    private val service = CameraPresenceService(repository, AntiCheatProperties())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun stored(presence: CameraPresence?) {
        given(repository.findByGameIdAndRoundNumberAndIdentity("g1", 1, "alice")).willReturn(presence)
    }

    private fun presence(
        hasPublished: Boolean = false,
        hasGoneDark: Boolean = false,
        darkEvents: Int = 0,
    ) = CameraPresence(gameId = "g1", roundNumber = 1, identity = "alice").also {
        it.hasPublished = hasPublished
        it.hasGoneDark = hasGoneDark
        it.darkEvents = darkEvents
    }

    private fun saved(): CameraPresence {
        val captor = ArgumentCaptor.forClass(CameraPresence::class.java)

        verify(repository).save(nn(captor.capture()))

        return captor.value
    }

    @Test
    fun `a player publishing a camera is recorded once`() {
        stored(null)

        service.markPublished("g1", 1, "alice")

        assertThat(saved().hasPublished).isTrue()
        assertThat(saved().firstPublishedAt).isNotNull()
    }

    @Test
    fun `a retried publish event is not a second appearance`() {
        // LiveKit retries on any non-2xx, so the same event does arrive twice.
        stored(presence(hasPublished = true))

        service.markPublished("g1", 1, "alice")

        verify(repository, never()).save(nn(any(CameraPresence::class.java)))
    }

    @Test
    fun `a camera that was on and stopped is recorded as going dark`() {
        stored(presence(hasPublished = true))

        service.markDark("g1", 1, "alice")

        val record = saved()

        assertThat(record.hasGoneDark).isTrue()
        assertThat(record.darkEvents).isEqualTo(1)
        assertThat(record.lastDarkAt).isNotNull()
    }

    @Test
    fun `each cut is counted so flapping reads differently from one deliberate one`() {
        stored(presence(hasPublished = true, hasGoneDark = true, darkEvents = 3))

        service.markDark("g1", 1, "alice")

        assertThat(saved().darkEvents).isEqualTo(4)
    }

    @Test
    fun `a player who never turned the camera on has not gone dark`() {
        // Never appearing and disappearing mean different things to whoever reads
        // this later, and only one of them needs a connection to explain it.
        stored(presence(hasPublished = false))

        service.markDark("g1", 1, "alice")

        verify(repository, never()).save(nn(any(CameraPresence::class.java)))
    }

    @Test
    fun `an event for a participant we never saw is ignored`() {
        stored(null)

        service.markDark("g1", 1, "alice")

        verify(repository, never()).save(nn(any(CameraPresence::class.java)))
    }

    @Test
    fun `presence is read back per round`() {
        val rows = listOf(presence(hasPublished = true))

        given(repository.findByGameIdAndRoundNumber(anyString(), anyInt())).willReturn(rows)

        assertThat(service.presenceFor("g1", 1)).isEqualTo(rows)
    }
}
