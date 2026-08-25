package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.maintenance.MaintenancePolicy
import com.playchess2earn.chess.shared.maintenance.MaintenanceStatePort
import com.playchess2earn.chess.shared.maintenance.MaintenanceProperties
import com.playchess2earn.chess.shared.maintenance.PausedGamePort
import com.playchess2earn.chess.shared.maintenance.PausedGameSnapshot
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import java.math.BigDecimal
import java.time.Instant


class MaintenanceControllerTest {

    private val pausedGamePort = mock(PausedGamePort::class.java)

    /** No runtime window: these tests drive the config flag. */
    private val maintenanceState = mock(MaintenanceStatePort::class.java)

    private fun controller(enabled: Boolean = true, backAt: Instant? = null) =
        MaintenanceController(
            MaintenancePolicy(MaintenanceProperties(enabled = enabled, backAt = backAt), maintenanceState),
            pausedGamePort,
        )

    private val snapshot = PausedGameSnapshot(
        gameId = "g-1",
        opponentNickname = "qwerty56",
        fen = "8/8/8/8/8/8/8/8 w - - 0 14",
        moveNumber = 14,
        whiteClockSeconds = 1734,
        blackClockSeconds = 1788,
        stakeUsd = BigDecimal("10.00"),
        viewerSide = "WHITE",
    )

    private fun signIn(userId: Long = 7L) {
        val user = User(id = userId, email = "p@example.com", nickname = "p", roles = listOf(UserRole.USER))

        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(UserPrincipal(user), null, emptyList())
    }

    private fun signInAnonymously() {
        SecurityContextHolder.getContext().authentication =
            AnonymousAuthenticationToken("key", "anonymous", listOf(SimpleGrantedAuthority("ROLE_ANONYMOUS")))
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    @Test
    fun `a healthy platform answers 200 and says it is up`() {
        val status = controller(enabled = false).status()

        assertThat(status.enabled).isFalse()
        assertThat(status.pausedGame).isNull()
    }

    @Test
    fun `the wall reports its estimate as an ISO instant plus the wait`() {
        val backAt = Instant.now().plusSeconds(1500)

        val status = controller(backAt = backAt).status()

        assertThat(status.enabled).isTrue()
        assertThat(status.backAt).isEqualTo(backAt.toString())
        assertThat(status.etaMinutes).isEqualTo(25)
    }

    @Test
    fun `a guest is told the platform is down and nothing about anybody's game`() {
        signInAnonymously()

        val status = controller().status()

        assertThat(status.enabled).isTrue()
        assertThat(status.pausedGame).isNull()
        verify(pausedGamePort, never()).pausedGameOf(org.mockito.ArgumentMatchers.anyLong())
    }

    @Test
    fun `a signed-in player gets their own frozen board`() {
        signIn(userId = 7L)
        given(pausedGamePort.pausedGameOf(7L)).willReturn(snapshot)

        val paused = controller().status().pausedGame

        assertThat(paused).isNotNull
        assertThat(paused!!.opponentNickname).isEqualTo("qwerty56")
        assertThat(paused.moveNumber).isEqualTo(14)
        assertThat(paused.whiteClockSeconds).isEqualTo(1734)
        assertThat(paused.stakeUsd).isEqualByComparingTo("10.00")
        assertThat(paused.viewerSide).isEqualTo("WHITE")
    }

    /**
     * This endpoint is polled. A running-games lookup on every poll of a healthy
     * platform would be a query per client per interval for an answer no screen
     * is going to draw.
     */
    @Test
    fun `a healthy platform never looks up a game`() {
        signIn()

        controller(enabled = false).status()

        verify(pausedGamePort, never()).pausedGameOf(org.mockito.ArgumentMatchers.anyLong())
    }
}
