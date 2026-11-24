package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

/** What a fair-play consent is for (EG-825). */
enum class FairPlayConsentScope {
    /** The checks paid modes run on: the condition of entering one. */
    PROCTORING,

    /** Playing where everyone sees everyone. Optional, and its own consent. */
    ARENA,
}

/**
 * One grant of fair-play consent (EG-825), kept as a record: revoking sets
 * [revokedAt] and a later grant is a new row, so what a player agreed to, to
 * which version, when and from where stays readable after they change their
 * mind.
 */
@Entity
@Table(
    name = "fair_play_consents",
    indexes = [Index(name = "idx_fair_play_consents_user_scope", columnList = "user_id, scope")],
)
class FairPlayConsent(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val scope: FairPlayConsentScope,
    /** The consent text's version the player accepted. */
    @Column(nullable = false)
    val version: Int,
    @Column(name = "granted_at", nullable = false)
    val grantedAt: Instant,
    @Column(name = "revoked_at")
    val revokedAt: Instant? = null,
    @Column(length = 64)
    val ip: String? = null,
    @Column(name = "user_agent", length = 255)
    val userAgent: String? = null,
) : AbstractEntity()

fun FairPlayConsent.revoked(at: Instant): FairPlayConsent =
    FairPlayConsent(
        id = this.id,
        userId = this.userId,
        scope = this.scope,
        version = this.version,
        grantedAt = this.grantedAt,
        revokedAt = at,
        ip = this.ip,
        userAgent = this.userAgent,
    ).apply {
        this.createdAt = this@revoked.createdAt
    }

interface FairPlayConsentRepository : JpaRepository<FairPlayConsent, Long> {
    /** A player's live grants of one scope, any version, newest first. */
    fun findByUserIdAndScopeAndRevokedAtIsNullOrderByGrantedAtDesc(
        userId: Long,
        scope: FairPlayConsentScope,
    ): List<FairPlayConsent>

    fun existsByUserIdAndScopeAndVersionAndRevokedAtIsNull(
        userId: Long,
        scope: FairPlayConsentScope,
        version: Int,
    ): Boolean
}
