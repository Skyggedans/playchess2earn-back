package com.playchess2earn.chess.session

import com.playchess2earn.chess.session.dto.SessionDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.jwt.TokenDenylistService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID


/**
 * Auth-session registry: created at login, listed and revoked from Settings →
 * Active sessions, and rotated on token refresh. Device name / User-Agent / IP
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
) {
    /**
     * Persist a new session for the just-authenticated user and return its id, to
     * be embedded as the `sid` in both tokens. Called from the login and OAuth
     * success paths (OAuth has no device-name header — that stays null).
     */
    @Transactional
    fun create(userId: Long, request: HttpServletRequest): String = persist(
        userId = userId,
        deviceName = request.getHeader(DEVICE_NAME_HEADER)?.take(MAX_DEVICE_NAME),
        userAgent = request.getHeader("User-Agent")?.take(MAX_USER_AGENT),
        ipAddress = clientIp(request),
    )

    /**
     * Rotate the session on token refresh. An existing, non-revoked session is
     * kept (its `sid` survives rotation) and its activity bumped — this is the
     * durable revoke gate: a missing or revoked row means the device was revoked,
     * so refresh is rejected even after its access token would expire. A refresh
     * token with no `sid` (issued before sessions existed, or malformed) is
     * upgraded to a fresh session — capturing the request's device metadata so the
     * current device gets a real label — so the user gains a manageable one.
     */
    @Transactional
    fun rotate(userId: Long, sessionId: String?, request: HttpServletRequest): String {
        val id = sessionId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: return create(userId, request)

        val session = authSessionRepository.findByIdAndUserId(id, userId)

        if (session == null || session.revoked) {
            throw ApiException(HttpStatus.UNAUTHORIZED, "Session revoked")
        }

        session.lastActiveAt = Instant.now()
        authSessionRepository.save(session)

        return session.id.toString()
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
     * Revoke one of the user's own sessions. Flips the durable DB flag first (so a
     * refresh can never revive it), then adds the session to the Redis denylist for
     * immediate access-token cutoff. Returns 404 for a missing, not-owned, or
     * malformed id alike — no existence enumeration.
     */
    @Transactional
    fun revoke(userId: Long, sessionId: String) {
        val id = parseUuid(sessionId)

        val session = authSessionRepository.findByIdAndUserId(id, userId)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Session not found")

        session.revoked = true
        authSessionRepository.save(session)

        tokenDenylistService.revoke(session.id.toString())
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

    /**
     * Best-effort client IP: the first hop of `X-Forwarded-For` (Traefik sits in
     * front) else the socket address. Untrusted and spoofable — display only.
     */
    private fun clientIp(request: HttpServletRequest): String? =
        (request.getHeader("X-Forwarded-For")?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.remoteAddr)
            ?.take(MAX_IP)

    companion object {
        const val DEVICE_NAME_HEADER = "X-Device-Name"

        private const val MAX_DEVICE_NAME = 255
        private const val MAX_USER_AGENT = 1024
        private const val MAX_IP = 45
    }
}
