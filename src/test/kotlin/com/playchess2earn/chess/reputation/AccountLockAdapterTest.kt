package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.util.Date


class AccountLockAdapterTest {

    private val accountLockService = mock(AccountLockService::class.java)

    private val adapter = AccountLockAdapter(accountLockService)

    private val lockedAt = Date()
    private val until = Date(lockedAt.time + 30L * 86_400_000)

    private fun user() =
        User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    @Test
    fun `maps a standing lock field-for-field`() {
        given(accountLockService.activeLock(7L)).willReturn(
            AccountLock(
                user = user(),
                reason = "Engine assistance confirmed by Tribunal",
                caseId = 1531L,
                lockedAt = lockedAt,
                lockedUntil = until,
                kind = AccountLockKind.FREEZE,
            ),
        )

        val snapshot = adapter.lockFor(7L)

        assertThat(snapshot?.reason).isEqualTo("Engine assistance confirmed by Tribunal")
        assertThat(snapshot?.caseId).isEqualTo(1531L)
        assertThat(snapshot?.lockedAt).isEqualTo(lockedAt)
        assertThat(snapshot?.lockedUntil).isEqualTo(until)
        assertThat(snapshot?.kind).isEqualTo(AccountLockKind.FREEZE)
    }

    @Test
    fun `a permanent lock keeps its null term through the mapping`() {
        given(accountLockService.activeLock(7L)).willReturn(
            AccountLock(user = user(), reason = "r", lockedAt = lockedAt, lockedUntil = null),
        )

        assertThat(adapter.lockFor(7L)?.lockedUntil).isNull()
    }

    @Test
    fun `no standing lock maps to null`() {
        given(accountLockService.activeLock(7L)).willReturn(null)

        assertThat(adapter.lockFor(7L)).isNull()
    }
}
