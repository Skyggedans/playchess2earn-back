package com.playchess2earn.chess.session

import com.playchess2earn.chess.session.dto.SessionDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import com.playchess2earn.chess.shared.web.RevokedSockets
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.Duration
import java.time.Instant
import java.util.UUID


/**
 * Auth-session registry: created at login, listed and revoked from Settings →
 * Active sessions, rotated on token refresh, ended on sign-out, and revoked all
 * at once by a password reset or the account's closure. Device name / User-Agent / IP
 * are untrusted client-supplied data, stored truncated for display only — never
 * used in an auth decision.
 *
 * Operates on a resolved `userId` (callers resolve it via `UserService`) rather
 * than depending on `UserService` itself — that keeps the bean graph acyclic, so
 * `UserService.updateRefreshToken` can depend on this service for [rotate].
 */
@Service
class SessionService(
    private val authSessionRepository: AuthSessionRepository,
    private val tokenDenylistService: TokenDenylistService,
    private val revokedSockets: RevokedSockets,
    private val accountStatus: AccountStatusProvider,
    /** How long the generation just spent is still taken, for a second tab refreshing the same pair. */
    private val refreshReuseGrace: Duration = REFRESH_REUSE_GRACE,
) {
    /**
     * Persist a new session for the just-authenticated user and return its id, to
     * be embedded as the `sid` in both tokens. Called from the login, OAuth and
     * wallet success paths (OAuth has no device-name header — that stays null).
     * A closed account gets none (see [requireOpen]).
     */
    @Transactional
    fun create(userId: Long, request: HttpServletRequest): String {
        requireOpen(userId)

        return persist(
            userId = userId,
            deviceName = request.getHeader(DEVICE_NAME_HEADER)?.take(MAX_DEVICE_NAME),
            userAgent = request.getHeader("User-Agent")?.take(MAX_USER_AGENT),
            ipAddress = ClientIpUtil.resolve(request),
        )
    }

    /**
     * Rotate the session on token refresh. An existing, non-revoked session is
     * kept (its `sid` survives rotation) and its activity bumped — this is the
     * durable revoke gate: a missing or revoked row means the device was revoked,
     * so refresh is rejected even after its access token would expire. A refresh
     * token with no `sid` (issued before sessions existed, or malformed) is
     * upgraded to a fresh session — capturing the request's device metadata so the
     * current device gets a real label — so the user gains a manageable one.
     *
     * [generation] is the presented refresh token's (EG-693). The current one is
     * spent and the session moves to the next. The one spent just before is
     * taken for [refreshReuseGrace] after that, and answered with the current
     * generation: two tabs share the stored pair and may both refresh it at
     * once. Any other generation is a spent token in a second pair of hands,
     * the thief's or the owner's: the whole session is revoked, and stays
     * revoked through the 401 that follows.
     */
    @Transactional(noRollbackFor = [ApiException::class])
    fun rotate(userId: Long, sessionId: String?, generation: Int, request: HttpServletRequest): RotatedSession {
        val id = sessionId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return RotatedSession(create(userId, request), generation = 0)

        requireOpen(userId)

        val session = authSessionRepository.findByIdAndUserId(id, userId)

        if (session == null || session.revoked) {
            throw ApiException(HttpStatus.UNAUTHORIZED, "Session revoked")
        }

        val now = Instant.now()
        val justSpent =
            generation == session.refreshGeneration - 1 &&
                session.refreshedAt?.let { now.isBefore(it.plus(refreshReuseGrace)) } == true

        if (generation == session.refreshGeneration) {
            session.refreshGeneration += 1
            session.refreshedAt = now
        } else if (!justSpent) {
            revokeLive(listOf(session))

            throw ApiException(HttpStatus.UNAUTHORIZED, "Refresh token reused")
        }

        session.lastActiveAt = now
        authSessionRepository.save(session)

        return RotatedSession(session.id.toString(), session.refreshGeneration)
    }

    /** The user's non-revoked sessions, newest activity first; [currentSid] flags "this device". */
    fun list(userId: Long, currentSid: String?): List<SessionDto> =
        authSessionRepository
            .findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(userId)
            .map { session ->
                SessionDto(
                    id = session.id.toString(),
                    deviceName = session.deviceName,
                    userAgent = session.userAgent,
                    lastActiveAt = session.lastActiveAt.toEpochMilli(),
                    isCurrent = session.id.toString() == currentSid,
                )
            }

    /**
     * Revoke one of the user's own sessions, from Settings → Active sessions (see
     * [revokeLive]). Returns 404 for a missing, not-owned, or malformed id alike —
     * no existence enumeration.
     */
    @Transactional
    fun revoke(userId: Long, sessionId: String) {
        val id = parseUuid(sessionId)

        val session = authSessionRepository.findByIdAndUserId(id, userId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Session not found")

        revokeLive(listOf(session))
    }

    /**
     * Ends the sessions a sign-out names (EG-538): [sessionIds] are the `sid`s of
     * tokens the caller still holds, so no owner is checked -- the signed token
     * is the proof. A revoked, missing or malformed one is signed out already
     * and is left alone, so a second sign-out writes nothing.
     */
    @Transactional
    fun end(sessionIds: Collection<String>) {
        val ids = sessionIds.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }

        if (ids.isEmpty()) return

        revokeLive(authSessionRepository.findAllById(ids))
    }

    /**
     * Revokes every live session of [userId] (EG-538): a password reset, where
     * the owner expects every device signed out, and a closed account, whose
     * sockets close and whose tokens are cut off at once. The filter and the
     * refresh refuse a closed account's tokens too (EG-540), from the moment
     * the closure commits.
     */
    @Transactional
    fun revokeAll(userId: Long) {
        revokeLive(authSessionRepository.findByUserIdAndRevokedFalseOrderByLastActiveAtDesc(userId))
    }

    /**
     * The one way a session is revoked. Flips the durable DB flag first (so a
     * refresh can never revive it), then adds the session to the Redis denylist
     * for immediate access-token cutoff. A session revoked already is skipped:
     * its key is not written again, so its expiry is not pushed back.
     *
     * The sessions' sockets on this replica close once the revoke commits; the
     * other replicas close theirs on their next presence sweep (EG-537). Not
     * before the commit: the device is told at once, and its client tries a
     * refresh straight away, which must find the row revoked.
     */
    private fun revokeLive(sessions: Collection<AuthSession>) {
        val live = sessions.filterNot { it.revoked }

        if (live.isEmpty()) return

        live.forEach {
            it.revoked = true
            authSessionRepository.save(it)
        }

        val ids = live.map { it.id.toString() }

        ids.forEach(tokenDenylistService::revoke)

        afterCommit { revokedSockets.closeAuthSessions(ids) }
    }

    /**
     * A closed account gets no session and keeps none alive (EG-540). Every way
     * in comes through here -- password, Google and wallet through [create], a
     * refresh through [rotate] -- so no sign-in path can step around it,
     * however it found the user.
     */
    private fun requireOpen(userId: Long) {
        if (!accountStatus.isOpen(userId)) throw CodedApiException.accountClosed()
    }

    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = action()
            },
        )
    }

    private fun persist(userId: Long, deviceName: String?, userAgent: String?, ipAddress: String?): String {
        val id = UUID.randomUUID()

        authSessionRepository.save(
            AuthSession(
                id = id,
                userId = userId,
                deviceName = deviceName,
                userAgent = userAgent,
                ipAddress = ipAddress,
                lastActiveAt = Instant.now(),
            )
        )

        return id.toString()
    }

    private fun parseUuid(value: String): UUID = try {
        UUID.fromString(value)
    } catch (_: IllegalArgumentException) {
        throw ApiException(HttpStatus.NOT_FOUND, "Session not found")
    }

    companion object {
        const val DEVICE_NAME_HEADER = "X-Device-Name"

        private const val MAX_DEVICE_NAME = 255
        private const val MAX_USER_AGENT = 1024

        private val REFRESH_REUSE_GRACE: Duration = Duration.ofSeconds(30)
    }
}

/** What a refresh left of the session: its `sid`, and the generation the new refresh token carries. */
data class RotatedSession(
    val id: String,
    val generation: Int,
)
