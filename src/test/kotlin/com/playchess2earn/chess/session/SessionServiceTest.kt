package com.playchess2earn.chess.session

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.http.HttpStatus
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionSynchronizationUtils
import java.time.Instant
import java.util.UUID


class SessionServiceTest {

    private val authSessionRepository = mock(AuthSessionRepository::class.java)
    private val tokenDenylistService = mock(TokenDenylistService::class.java)
    private val request = mock(HttpServletRequest::class.java)
    private val revokedSockets = mock(RevokedSockets::class.java)
    private val service = SessionService(authSessionRepository, tokenDenylistService, revokedSockets)

    // Launders a Mockito captor (platform null) into a non-null type.
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun session(id: UUID, userId: Long, revoked: Boolean = false) =
        AuthSession(id = id, userId = userId, revoked = revoked, lastActiveAt = Instant.ofEpochMilli(1_000))

    @Test
    fun `revoke flips the flag and denylists an owned session`() {
        val id = UUID.randomUUID()
        val existing = session(id, userId = 7)

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(existing)

        service.revoke(7, id.toString())

        assertThat(existing.revoked).isTrue()
        verify(authSessionRepository).save(existing)
        verify(tokenDenylistService).revoke(id.toString())
    }

    /** Runs [revoke] in a transaction that ends with [completion], as the real one does on commit or rollback. */
    private fun inTransaction(
        revoke: () -> Unit,
        completion: () -> Unit,
    ) {
        TransactionSynchronizationManager.initSynchronization()

        try {
            revoke()
            completion()
        } finally {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    @Test
    fun `revoke closes the session's sockets on this replica once the revoke commits, not before`() {
        // EG-537: the device is told at once, and its client tries a refresh
        // straight away. Told before the commit, it could find the row not yet
        // revoked and be handed fresh tokens.
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(session(id, userId = 7))

        inTransaction(
            revoke = {
                service.revoke(7, id.toString())

                verifyNoInteractions(revokedSockets)
            },
            completion = TransactionSynchronizationUtils::triggerAfterCommit,
        )

        @Suppress("UNCHECKED_CAST")
        val closed = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<String>>

        verify(revokedSockets).closeAuthSessions(nn(closed.capture()))
        assertThat(closed.value).containsExactly(id.toString())
    }

    @Test
    fun `a revoke that rolls back closes no socket`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(session(id, userId = 7))

        inTransaction(
            revoke = { service.revoke(7, id.toString()) },
            completion = { TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) },
        )

        verifyNoInteractions(revokedSockets)
    }

    @Test
    fun `revoke of a session the caller does not own is a 404 and never denylists`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(null)

        val ex = assertThrows(ApiException::class.java) { service.revoke(7, id.toString()) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verifyNoInteractions(tokenDenylistService)
    }

    @Test
    fun `revoke with a malformed id is a 404 without touching persistence`() {
        val ex = assertThrows(ApiException::class.java) { service.revoke(7, "not-a-uuid") }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.NOT_FOUND)
        verifyNoInteractions(authSessionRepository, tokenDenylistService)
    }

    @Test
    fun `rotate keeps the sid and bumps activity for a live session`() {
        val id = UUID.randomUUID()
        val existing = session(id, userId = 7)

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(existing)

        val result = service.rotate(7, id.toString(), request)

        assertThat(result).isEqualTo(id.toString())
        assertThat(existing.lastActiveAt).isAfter(Instant.ofEpochMilli(1_000))
        verify(authSessionRepository).save(existing)
    }

    @Test
    fun `rotate rejects a revoked session so a refresh cannot revive it`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(session(id, 7, revoked = true))

        val ex = assertThrows(ApiException::class.java) { service.rotate(7, id.toString(), request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `rotate rejects a missing session`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(null)

        val ex = assertThrows(ApiException::class.java) { service.rotate(7, id.toString(), request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `rotate upgrades a legacy null-sid token to a fresh session`() {
        val result = service.rotate(7, null, request)

        val saved = ArgumentCaptor.forClass(AuthSession::class.java)

        verify(authSessionRepository).save(nn(saved.capture()))
        assertThat(saved.value.userId).isEqualTo(7)
        assertThat(saved.value.revoked).isFalse()
        assertThat(result).isEqualTo(saved.value.id.toString())
    }

    @Test
    fun `list flags only the caller's own session as current`() {
        val current = UUID.randomUUID()
        val other = UUID.randomUUID()

        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(7))
            .willReturn(listOf(session(current, 7), session(other, 7)))

        val dtos = service.list(7, current.toString())

        assertThat(dtos.single { it.isCurrent }.id).isEqualTo(current.toString())
        assertThat(dtos.filter { it.isCurrent }).hasSize(1)
        assertThat(dtos.map { it.lastActiveAt }).containsOnly(1_000L)
    }
}
