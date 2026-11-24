package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.fairplay.dto.FairPlayConsentDto
import com.playchess2earn.chess.fairplay.dto.FairPlayConsentGrantDto
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Explicit, versioned, revocable consent to the fair-play system (EG-825).
 *
 * Consent gates the paid modes only: free and rated play never ask for it,
 * because a service conditioned on processing it does not need is not freely
 * consented to. A grant counts only for the version in force — bumping
 * `fairplay.consent.current-version` makes every older one read as none.
 */
@Service
class FairPlayConsentService(
    private val repository: FairPlayConsentRepository,
    private val properties: FairPlayProperties,
) {
    private val currentVersion: Int get() = properties.consent.currentVersion

    @Transactional(readOnly = true)
    fun current(userId: Long): FairPlayConsentDto =
        FairPlayConsentDto(
            currentVersion = currentVersion,
            proctoring = liveGrant(userId, FairPlayConsentScope.PROCTORING),
            arena = liveGrant(userId, FairPlayConsentScope.ARENA),
        )

    /**
     * Records a grant of [scope] for [version], which must be the version in
     * force — a client holding an older text gets 409 and shows the new one.
     * Granting what is already granted changes nothing.
     */
    @Transactional
    fun grant(
        userId: Long,
        scope: FairPlayConsentScope,
        version: Int,
        ip: String?,
        userAgent: String?,
    ): FairPlayConsentDto {
        if (version != currentVersion) {
            throw ApiException(HttpStatus.CONFLICT, "The fair-play terms have changed; read the current version first")
        }

        if (!repository.existsByUserIdAndScopeAndVersionAndRevokedAtIsNull(userId, scope, version)) {
            val _ =
                repository.save(
                    FairPlayConsent(
                        userId = userId,
                        scope = scope,
                        version = version,
                        grantedAt = Instant.now(),
                        ip = ip?.take(IP_LENGTH),
                        userAgent = userAgent?.take(USER_AGENT_LENGTH),
                    ),
                )
        }

        return current(userId)
    }

    /** Withdraws every live grant of [scope]; the records stay, marked revoked. */
    @Transactional
    fun revoke(
        userId: Long,
        scope: FairPlayConsentScope,
    ): FairPlayConsentDto {
        val now = Instant.now()

        repository.findByUserIdAndScopeAndRevokedAtIsNullOrderByGrantedAtDesc(userId, scope).forEach {
            val _ = repository.save(it.revoked(now))
        }

        return current(userId)
    }

    /** Whether [userId] may enter a paid mode: a live proctoring grant of the version in force. */
    @Transactional(readOnly = true)
    fun hasProctoringConsent(userId: Long): Boolean =
        repository.existsByUserIdAndScopeAndVersionAndRevokedAtIsNull(userId, FairPlayConsentScope.PROCTORING, currentVersion)

    private fun liveGrant(
        userId: Long,
        scope: FairPlayConsentScope,
    ): FairPlayConsentGrantDto? =
        repository
            .findByUserIdAndScopeAndRevokedAtIsNullOrderByGrantedAtDesc(userId, scope)
            .firstOrNull { it.version == currentVersion }
            ?.let { FairPlayConsentGrantDto(version = it.version, grantedAt = it.grantedAt.toEpochMilli()) }

    private companion object {
        const val IP_LENGTH = 64
        const val USER_AGENT_LENGTH = 255
    }
}
