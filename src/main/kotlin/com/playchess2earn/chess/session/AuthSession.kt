package com.playchess2earn.chess.session

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID


/**
 * One login session for a user's device/browser, created at sign-in and shown in
 * Settings → Active sessions. Its [id] is the `sid` embedded in that session's
 * access + refresh tokens, so a request can be matched back to its row ("this
 * device") and a token can be revoked by session.
 *
 * Revocation is a soft [revoked] flag rather than a delete: the row stays
 * auditable, and — crucially — a still-valid refresh token can't recreate a row
 * that no longer exists and slip past the revoke. The refresh flow rejects a
 * session whose row is missing or revoked.
 *
 * The [id] is app-assigned before persisting (we need it to mint the tokens), so
 * `save()` does a merge (a pre-insert SELECT then INSERT). That's fine: it only
 * happens at login/refresh, never on the per-request path.
 */
@Entity
@Table(name = "auth_sessions")
class AuthSession(
    @Id
    val id: UUID,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Column(name = "device_name")
    val deviceName: String? = null,

    /** As much as SessionService keeps; at the default 255, a longer one failed the sign-in (EG-500). */
    @Column(name = "user_agent", length = 1024)
    val userAgent: String? = null,

    @Column(name = "ip_address")
    val ipAddress: String? = null,

    @Column(nullable = false)
    var revoked: Boolean = false,

    @Column(name = "last_active_at", nullable = false)
    var lastActiveAt: Instant = Instant.now(),

    /**
     * The generation of the one refresh token this session will still take;
     * each refresh spends it and moves it on (EG-693). Zero for the pair a
     * sign-in hands out.
     */
    @Column(name = "refresh_generation", nullable = false)
    var refreshGeneration: Int = 0,

    /** When [refreshGeneration] last moved on; null until the first refresh. */
    @Column(name = "refreshed_at")
    var refreshedAt: Instant? = null,
) : AbstractEntity()
