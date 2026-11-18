package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.AccountLockKind
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.util.Date
import java.util.Optional


class AccountLockServiceTest {

    private val accountLockRepository = mock(AccountLockRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)

    private val service = AccountLockService(accountLockRepository, userRepository)

    // Launders a Mockito matcher/captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val now = Date()
    private val yesterday = Date(now.time - 86_400_000)
    private val in30Days = Date(now.time + 30L * 86_400_000)

    private fun user() =
        User(id = 7L, email = "a@example.com", nickname = "accused", roles = listOf(UserRole.USER))

    private fun lock(
        lockedUntil: Date? = null,
        liftedAt: Date? = null,
        kind: AccountLockKind = AccountLockKind.FREEZE,
    ) = AccountLock(
        id = 1L,
        kind = kind,
        user = user(),
        reason = "Engine assistance confirmed by Tribunal",
        caseId = 1531L,
        lockedAt = yesterday,
        lockedUntil = lockedUntil,
        liftedAt = liftedAt,
    )

    private fun noStandingLock() {
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(emptyList())
    }

    @Test
    fun `lock with a null term persists a permanent lock`() {
        noStandingLock()
        given(userRepository.findById(7L)).willReturn(Optional.of(user()))
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lock(userId = 7L, reason = "Engine assistance confirmed by Tribunal", caseId = 1531L, until = null, kind = AccountLockKind.FREEZE)

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.lockedUntil).isNull()
        assertThat(captor.value.caseId).isEqualTo(1531L)
        assertThat(captor.value.reason).isEqualTo("Engine assistance confirmed by Tribunal")
    }

    @Test
    fun `lock with a term persists it`() {
        noStandingLock()
        given(userRepository.findById(7L)).willReturn(Optional.of(user()))
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lock(userId = 7L, reason = "Multi-accounting confirmed by Tribunal", caseId = 9L, until = in30Days, kind = AccountLockKind.FREEZE)

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        // A tolerance, never an exact Date: lockedAt is stamped inside the service.
        assertThat(captor.value.lockedUntil).isCloseTo(in30Days, 1000)
    }

    @Test
    fun `activeLock returns null once the term has passed, and writes nothing`() {
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L))
            .willReturn(listOf(lock(lockedUntil = yesterday)))

        assertThat(service.activeLock(7L)).isNull()

        // Expiry is computed, not swept — a read path must never write.
        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    @Test
    fun `activeLock returns null when the lock was lifted`() {
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(emptyList())

        assertThat(service.activeLock(7L)).isNull()
    }

    @Test
    fun `activeLock returns the standing lock`() {
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L))
            .willReturn(listOf(lock(lockedUntil = null)))

        assertThat(service.activeLock(7L)?.caseId).isEqualTo(1531L)
    }

    @Test
    fun `a permanent lock beats a timed one when both stand`() {
        val timed = lock(lockedUntil = in30Days)
        val permanent = lock(lockedUntil = null)

        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(listOf(timed, permanent))

        assertThat(service.activeLock(7L)).isSameAs(permanent)
    }

    @Test
    fun `lock is idempotent - an already-locked account keeps its existing lock`() {
        val standing = lock(lockedUntil = null)

        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(listOf(standing))

        assertThat(service.lock(userId = 7L, reason = "again", caseId = 2L, until = null, kind = AccountLockKind.FREEZE)).isSameAs(standing)

        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    @Test
    fun `re-resolving one case does not stack a second lock`() {
        noStandingLock()
        given(accountLockRepository.existsByCaseId(1531L)).willReturn(true)

        service.lock(userId = 7L, reason = "Engine assistance confirmed by Tribunal", caseId = 1531L, until = null, kind = AccountLockKind.FREEZE)

        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    /**
     * This runs inside `TribunalService.resolve`'s transaction — throwing here
     * would roll back the case status, the reputation event and the verdict.
     */
    @Test
    fun `an unknown user does not throw and does not lock`() {
        noStandingLock()
        given(userRepository.findById(7L)).willReturn(Optional.empty())

        assertThat(service.lock(userId = 7L, reason = "whatever", caseId = null, until = null, kind = AccountLockKind.FREEZE)).isNull()

        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    // ------------------------------------------------------------------ kind

    @Test
    fun `lock persists the kind it was asked for`() {
        noStandingLock()
        given(userRepository.findById(7L)).willReturn(Optional.of(user()))
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lock(userId = 7L, reason = "Fraud", caseId = null, until = null, kind = AccountLockKind.BAN)

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.kind).isEqualTo(AccountLockKind.BAN)
    }

    @Test
    fun `a ban over a standing freeze is written, and then governs`() {
        val freeze = lock(lockedUntil = null, kind = AccountLockKind.FREEZE)

        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(listOf(freeze))
        given(userRepository.findById(7L)).willReturn(Optional.of(user()))
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        val ban = service.lock(userId = 7L, reason = "Fraud", caseId = null, until = in30Days, kind = AccountLockKind.BAN)

        assertThat(ban?.kind).isEqualTo(AccountLockKind.BAN)

        // A permanent freeze ends later than a 30-day ban, and still the ban
        // is the one in force while it stands.
        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(listOf(freeze, ban!!))

        assertThat(service.activeLock(7L)).isSameAs(ban)
    }

    @Test
    fun `a freeze over a standing ban keeps the ban`() {
        val ban = lock(lockedUntil = null, kind = AccountLockKind.BAN)

        given(accountLockRepository.findAllByUserIdAndLiftedAtIsNull(7L)).willReturn(listOf(ban))

        assertThat(service.lock(userId = 7L, reason = "Review", caseId = null, until = null, kind = AccountLockKind.FREEZE))
            .isSameAs(ban)
        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    // ------------------------------------------------------------------ lift

    @Test
    fun `lift clears the lock a case created`() {
        given(accountLockRepository.findByCaseIdAndLiftedAtIsNull(1531L)).willReturn(lock())
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lift(caseId = 1531L, reason = "Overturned on appeal (case #1600)")

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.liftedAt).isNotNull()
        assertThat(captor.value.isInForce(Date())).isFalse()
    }

    @Test
    fun `lift records the reason and keeps the row as history`() {
        given(accountLockRepository.findByCaseIdAndLiftedAtIsNull(1531L)).willReturn(lock())
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lift(caseId = 1531L, reason = "Overturned on appeal (case #1600)")

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.liftReason).isEqualTo("Overturned on appeal (case #1600)")
        // The original sentence is still readable: a lift is a correction, not an
        // erasure, and the archive says what happened.
        assertThat(captor.value.reason).isEqualTo("Engine assistance confirmed by Tribunal")
        assertThat(captor.value.lockedAt).isEqualTo(yesterday)
    }

    /**
     * The JPA trap: [AccountLock] is an entity, not a data class, so a copy that
     * dropped the id would INSERT a second lock and leave the player locked by the
     * new row while the archive says they won their appeal.
     */
    @Test
    fun `lift updates the row rather than inserting a second one`() {
        given(accountLockRepository.findByCaseIdAndLiftedAtIsNull(1531L)).willReturn(lock())
        given(accountLockRepository.save(nn(any(AccountLock::class.java)))).willAnswer { it.arguments[0] }

        service.lift(caseId = 1531L, reason = "Overturned on appeal (case #1600)")

        val captor = ArgumentCaptor.forClass(AccountLock::class.java)

        verify(accountLockRepository).save(nn(captor.capture()))
        assertThat(captor.value.id).isEqualTo(1L)
    }

    @Test
    fun `lift on a case that locked nothing is a no-op`() {
        given(accountLockRepository.findByCaseIdAndLiftedAtIsNull(1531L)).willReturn(null)

        assertThat(service.lift(caseId = 1531L, reason = "Overturned on appeal")).isNull()

        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }

    @Test
    fun `lift never touches a lock from another case`() {
        given(accountLockRepository.findByCaseIdAndLiftedAtIsNull(9999L)).willReturn(null)

        service.lift(caseId = 9999L, reason = "Overturned on appeal")

        verify(accountLockRepository, never()).save(nn(any(AccountLock::class.java)))
    }
}
