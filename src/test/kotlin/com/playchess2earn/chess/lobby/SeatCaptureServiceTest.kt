package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.math.BigDecimal
import java.time.Instant

/**
 * What a Full seat is held to (GR-PRES-17), and the consent record behind it:
 * one row per board and player, written by the create, accept or search that
 * seated them, naming the sources they agreed to keep live and when.
 *
 * A seat that sent no `screenCapable` stores nothing. What it is held to then
 * is the operator's switch: nothing while the client that declares is not yet
 * deployed, camera and microphone once it is, so that leaving the field out is
 * no way around the rule.
 */
class SeatCaptureServiceTest {
    private val repository = mock(SeatCaptureConsentRepository::class.java)

    private val service = SeatCaptureService(repository, RecordingProperties())

    private val creator = User(id = 7L, email = "creator@example.com", nickname = "creator", roles = listOf(UserRole.USER))

    private fun board(recordable: Boolean) =
        LobbyGame(
            id = "g1",
            bet = BigDecimal.TEN,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = recordable,
            side = GameSideSelection.WHITE,
            whitePlayer = creator,
            creatorNickname = creator.nickname,
            type = GameType.PUBLIC,
            creator = creator,
        )

    /** The one row [SeatCaptureService.declare] saved, now also what a lookup finds. */
    private fun saved(): SeatCaptureConsent {
        val captor = ArgumentCaptor.forClass(SeatCaptureConsent::class.java)
        verify(repository).save(captor.capture())
        val row = captor.value
        given(repository.findByLobbyIdAndUserId(row.lobbyId, row.userId)).willReturn(row)

        return row
    }

    @Test
    fun `a Full seat that can share a screen must keep camera, microphone and screen live`() {
        service.declare(board(recordable = true), 7L, screenCapable = true)

        val row = saved()

        assertThat(row.lobbyId).isEqualTo("g1")
        assertThat(row.userId).isEqualTo(7L)
        assertThat(row.requiresScreen).isTrue()
        assertThat(service.requiredSources("g1", 7L))
            .isEqualTo(setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE, CaptureSource.SCREEN_SHARE))
    }

    @Test
    fun `a Full seat on a device with no screen capture must keep camera and microphone live`() {
        service.declare(board(recordable = true), 7L, screenCapable = false)

        val row = saved()

        assertThat(row.requiresCamera).isTrue()
        assertThat(row.requiresMicrophone).isTrue()
        assertThat(row.requiresScreen).isFalse()
        assertThat(service.requiredSources("g1", 7L)).isEqualTo(setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE))
    }

    @Test
    fun `a declaration says when it was made`() {
        val before = Instant.now()
        service.declare(board(recordable = true), 7L, screenCapable = true)
        val after = Instant.now()

        assertThat(saved().declaredAt).isBetween(before, after)
    }

    @Test
    fun `an Off board stores no declaration`() {
        service.declare(board(recordable = false), 7L, screenCapable = true)

        verify(repository, never()).save(any(SeatCaptureConsent::class.java))
    }

    @Test
    fun `a seat that sent nothing stores nothing`() {
        service.declare(board(recordable = true), 7L, screenCapable = null)

        verify(repository, never()).save(any(SeatCaptureConsent::class.java))
    }

    @Test
    fun `an undeclared seat is held to nothing while undeclared seats are not enforced`() {
        assertThat(service.requiredSources("g1", 7L)).isEmpty()
    }

    @Test
    fun `an undeclared seat must keep camera and microphone live once undeclared seats are enforced`() {
        val enforced = SeatCaptureService(repository, RecordingProperties(enforceUndeclared = true))

        assertThat(enforced.requiredSources("g1", 7L)).isEqualTo(setOf(CaptureSource.CAMERA, CaptureSource.MICROPHONE))
    }
}
