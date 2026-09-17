package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.Temporal
import jakarta.persistence.TemporalType
import java.util.Date

/**
 * One error the Flutter client reported about itself.
 *
 * Diagnostics, not user content: the row exists so that somebody can learn a
 * crash happened without being told by the player. Nothing here is served
 * back to anyone but an admin.
 *
 * Every string column carries an explicit width, and the wide ones are `TEXT`
 * on both the entity and the migration. `ddl-auto=update` rewrites a column to
 * whatever the entity says, so an unsized `String` would quietly narrow a
 * migration's `TEXT` to `varchar(255)` — the drift `auth_sessions.user_agent`
 * still carries.
 *
 * [userId] is the verified principal only, never anything the body claimed,
 * and a plain scalar with no foreign key, as `AuthSession.userId` and
 * `TournamentVisit.tournamentId` are: a diagnostics row must never be the
 * reason a user cannot be deleted.
 */
@Entity
@Table(
    name = "client_errors",
    indexes = [
        Index(name = "idx_client_errors_created_at", columnList = "created_at"),
        Index(name = "idx_client_errors_fingerprint", columnList = "fingerprint, created_at"),
    ],
)
class ClientError(
    /**
     * Identity, not a sequence: an append-only log table has no reason to
     * allocate ids in blocks of 50, and skipping the `<table>_seq` keeps the
     * bootstrap callback's sequence count untouched.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    /** One of the whitelisted kinds, or `OTHER` for anything the client invents. */
    @Column(nullable = false, length = 32)
    val kind: String,
    @Column(nullable = false, columnDefinition = "TEXT")
    val message: String,
    @Column(name = "error_type", length = 255)
    val errorType: String? = null,
    @Column(name = "stack_trace", columnDefinition = "TEXT")
    val stackTrace: String? = null,
    /** Client-computed group key; the admin summary groups on it. */
    @Column(nullable = false, length = 16)
    val fingerprint: String,
    @Column(length = 255)
    val source: String? = null,
    @Column(name = "http_method", length = 16)
    val httpMethod: String? = null,
    @Column(name = "http_status")
    val httpStatus: Int? = null,
    /** The matched route pattern (`/game/:id`), never the concrete URL. */
    @Column(length = 512)
    val route: String? = null,
    @Column(name = "user_id")
    val userId: Long? = null,
    @Column(name = "build_id", length = 64)
    val buildId: String? = null,
    @Column(length = 64)
    val platform: String? = null,
    @Column(name = "user_agent", length = 255)
    val userAgent: String? = null,
    @Column(name = "ip_address", length = 45)
    val ipAddress: String? = null,
    /**
     * When the client says it happened. A [Date] like [createdAt], because
     * that is the type family `TIMESTAMP(6)` maps to; an `Instant` would want
     * `WITH TIME ZONE` (V117) and the wire value is epoch millis anyway.
     */
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "occurred_at")
    val occurredAt: Date? = null,
) : AbstractEntity()
