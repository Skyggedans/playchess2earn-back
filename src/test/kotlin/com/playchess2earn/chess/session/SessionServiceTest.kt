package com.playchess2earn.chess.session

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyIterable
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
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

    /** The users whose account is closed, as the `user` module reports them. */
    private val closed = mutableSetOf<Long>()

    private val service =
        SessionService(authSessionRepository, tokenDenylistService, revokedSockets, AccountStatusProvider { it !in closed })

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

        val result = service.rotate(7, id.toString(), 0, request)

        assertThat(result.id).isEqualTo(id.toString())
        assertThat(result.generation).isEqualTo(1)
        assertThat(existing.lastActiveAt).isAfter(Instant.ofEpochMilli(1_000))
        verify(authSessionRepository).save(existing)
    }

    @Test
    fun `rotate rejects a revoked session so a refresh cannot revive it`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(session(id, 7, revoked = true))

        val ex = assertThrows(ApiException::class.java) { service.rotate(7, id.toString(), 0, request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `rotate rejects a missing session`() {
        val id = UUID.randomUUID()

        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(null)

        val ex = assertThrows(ApiException::class.java) { service.rotate(7, id.toString(), 0, request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.UNAUTHORIZED)
    }

    @Test
    fun `rotate upgrades a legacy null-sid token to a fresh session`() {
        val result = service.rotate(7, null, 0, request)

        val saved = ArgumentCaptor.forClass(AuthSession::class.java)

        verify(authSessionRepository).save(nn(saved.capture()))
        assertThat(saved.value.userId).isEqualTo(7)
        assertThat(saved.value.revoked).isFalse()
        assertThat(result.id).isEqualTo(saved.value.id.toString())
    }

    // ---- a closed account (EG-540) ----

    /**
     * The one rule every sign-in path meets: password, Google and wallet all
     * mint their session here. The wallet path used to sign a closed account
     * straight back in, so the rule lives where no path can step around it.
     */
    @Test
    fun `a closed account gets no new session`() {
        closed += 7

        val ex = assertThrows(CodedApiException::class.java) { service.create(7, request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
        verifyNoInteractions(authSessionRepository)
    }

    /** A refresh keeps its session alive here, so a closed account's live session must not get through either. */
    @Test
    fun `a closed account's session is not rotated, so a refresh mints nothing`() {
        val id = UUID.randomUUID()

        closed += 7
        given(authSessionRepository.findByIdAndUserId(id, 7)).willReturn(session(id, userId = 7))

        val ex = assertThrows(CodedApiException::class.java) { service.rotate(7, id.toString(), 0, request) }

        assertThat(ex.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
        verify(authSessionRepository, never()).save(nn(any(AuthSession::class.java)))
    }

    @Test
    fun `a closed account's token from before sessions is not upgraded to one`() {
        closed += 7

        val ex = assertThrows(CodedApiException::class.java) { service.rotate(7, null, 0, request) }

        assertThat(ex.code).isEqualTo(ApiErrorCode.ACCOUNT_DISABLED)
        verify(authSessionRepository, never()).save(nn(any(AuthSession::class.java)))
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

    // ---- ending sessions: sign-out, password reset, account closure (EG-538) ----

    /** The rows `findAllById` answers with: those of [sessions] that were asked for. */
    private fun rows(vararg sessions: AuthSession) {
        val byId = sessions.associateBy { it.id }

        given(authSessionRepository.findAllById(nn(anyIterable<UUID>()))).willAnswer { call ->
            @Suppress("UNCHECKED_CAST")
            (call.arguments[0] as Iterable<UUID>).mapNotNull(byId::get)
        }
    }

    /** The auth sessions whose sockets this replica was told to close. */
    private fun closedSessions(): Collection<String> {
        @Suppress("UNCHECKED_CAST")
        val closed = ArgumentCaptor.forClass(Collection::class.java) as ArgumentCaptor<Collection<String>>

        verify(revokedSockets).closeAuthSessions(nn(closed.capture()))

        return closed.value
    }

    @Test
    fun `end flips the flag and denylists every live session it is given`() {
        val a = session(UUID.randomUUID(), userId = 7)
        val b = session(UUID.randomUUID(), userId = 8)

        rows(a, b)

        service.end(setOf(a.id.toString(), b.id.toString()))

        assertThat(a.revoked).isTrue()
        assertThat(b.revoked).isTrue()
        verify(authSessionRepository).save(a)
        verify(authSessionRepository).save(b)
        verify(tokenDenylistService).revoke(a.id.toString())
        verify(tokenDenylistService).revoke(b.id.toString())
    }

    @Test
    fun `end leaves a revoked, a missing and a malformed session alone, and fails on none`() {
        // A second sign-out, a session revoked from Settings already, a token
        // naming a row that is gone: each is signed out already. Its key is not
        // written again, so its expiry is not pushed back either.
        val revoked = session(UUID.randomUUID(), userId = 7, revoked = true)

        rows(revoked)

        service.end(setOf(revoked.id.toString(), UUID.randomUUID().toString(), "not-a-uuid"))

        verify(authSessionRepository, never()).save(nn(any(AuthSession::class.java)))
        verifyNoInteractions(tokenDenylistService, revokedSockets)
    }

    @Test
    fun `end of no session asks nothing of anybody`() {
        service.end(emptySet())

        verifyNoInteractions(authSessionRepository, tokenDenylistService, revokedSockets)
    }

    @Test
    fun `end closes the ended sessions' sockets on this replica once it commits, not before`() {
        val ended = session(UUID.randomUUID(), userId = 7)
        val revoked = session(UUID.randomUUID(), userId = 7, revoked = true)

        rows(ended, revoked)

        inTransaction(
            revoke = {
                service.end(setOf(ended.id.toString(), revoked.id.toString()))

                verifyNoInteractions(revokedSockets)
            },
            completion = TransactionSynchronizationUtils::triggerAfterCommit,
        )

        assertThat(closedSessions()).containsExactly(ended.id.toString())
    }

    @Test
    fun `revokeAll ends every live session of the user`() {
        val a = session(UUID.randomUUID(), userId = 7)
        val b = session(UUID.randomUUID(), userId = 7)

        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(7)).willReturn(listOf(a, b))

        service.revokeAll(7)

        assertThat(a.revoked).isTrue()
        assertThat(b.revoked).isTrue()
        verify(authSessionRepository).save(a)
        verify(authSessionRepository).save(b)
        verify(tokenDenylistService).revoke(a.id.toString())
        verify(tokenDenylistService).revoke(b.id.toString())
    }

    @Test
    fun `revokeAll closes the user's sockets on this replica once it commits, not before`() {
        val a = session(UUID.randomUUID(), userId = 7)
        val b = session(UUID.randomUUID(), userId = 7)

        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(7)).willReturn(listOf(a, b))

        inTransaction(
            revoke = {
                service.revokeAll(7)

                verifyNoInteractions(revokedSockets)
            },
            completion = TransactionSynchronizationUtils::triggerAfterCommit,
        )

        assertThat(closedSessions()).containsExactlyInAnyOrder(a.id.toString(), b.id.toString())
    }

    @Test
    fun `revokeAll that rolls back closes no socket`() {
        val a = session(UUID.randomUUID(), userId = 7)

        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(7)).willReturn(listOf(a))

        inTransaction(
            revoke = { service.revokeAll(7) },
            completion = { TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK) },
        )

        verifyNoInteractions(revokedSockets)
    }

    @Test
    fun `revokeAll of a user with no live session writes nothing`() {
        given(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(7)).willReturn(emptyList())

        service.revokeAll(7)

        verify(authSessionRepository, never()).save(nn(any(AuthSession::class.java)))
        verifyNoInteractions(tokenDenylistService, revokedSockets)
    }
}
