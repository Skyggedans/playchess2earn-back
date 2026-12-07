package com.playchess2earn.chess.kickstarter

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
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.util.Date

/**
 * A Kickstarter backer of the PlayInChess Board (EG-877), from the backer
 * report the admin imports. One row per email, updated by every re-import;
 * the account link and the wall choice belong to the player and survive it.
 *
 * [email] and [amountCents] are never shown outside the admin: the wall reads
 * [publicName], the account's nickname, or [name] — and only when
 * [showPublicly], which is off until the backer turns it on.
 */
@Entity
@Table(
    name = "kickstarter_backers",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_backers_email", columnNames = ["email"])],
    indexes = [Index(name = "idx_kickstarter_backers_user", columnList = "linked_user_id")],
)
class Backer(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    /** Trimmed and lowercased. */
    @Column(nullable = false, length = 254)
    val email: String,
    @Column(nullable = false, length = 200)
    val name: String,
    @Column(nullable = false, length = 120)
    val tier: String,
    @Column(name = "amount_cents", nullable = false)
    val amountCents: Long,
    /** Kickstarter's own word: collected, dropped, refunded, … */
    @Column(name = "pledge_status", nullable = false, length = 40)
    val pledgeStatus: String,
    @Column(name = "active", nullable = false)
    val isActive: Boolean,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "backed_at")
    val backedAt: Date? = null,
    @Column(name = "linked_user_id")
    val linkedUserId: Long? = null,
    @Column(name = "show_publicly", nullable = false)
    val showPublicly: Boolean = false,
    @Column(name = "public_name", length = 60)
    val publicName: String? = null,
) : AbstractEntity()

fun Backer.copy(
    name: String = this.name,
    tier: String = this.tier,
    amountCents: Long = this.amountCents,
    pledgeStatus: String = this.pledgeStatus,
    isActive: Boolean = this.isActive,
    backedAt: Date? = this.backedAt,
    linkedUserId: Long? = this.linkedUserId,
    showPublicly: Boolean = this.showPublicly,
    publicName: String? = this.publicName,
): Backer =
    Backer(
        id = this.id,
        email = this.email,
        name = name,
        tier = tier,
        amountCents = amountCents,
        pledgeStatus = pledgeStatus,
        isActive = isActive,
        backedAt = backedAt,
        linkedUserId = linkedUserId,
        showPublicly = showPublicly,
        publicName = publicName,
    ).apply {
        createdAt = this@copy.createdAt
    }

interface BackerRepository : JpaRepository<Backer, Long> {
    fun findByEmail(email: String): Backer?

    fun findByLinkedUserId(linkedUserId: Long): Backer?

    fun findAllByLinkedUserIdIn(linkedUserIds: Collection<Long>): List<Backer>

    fun findAllByIsActiveTrueAndShowPubliclyTrue(): List<Backer>
}

/**
 * A pending link of an account to a backer: the SHA-256 of the six-digit code
 * mailed to the Kickstarter email, when it lapses, and the wrong tries so far.
 * One per account; a new request replaces it.
 */
@Entity
@Table(
    name = "kickstarter_backer_link_codes",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_backer_link_codes_user", columnNames = ["user_id"])],
)
class BackerLinkCode(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(name = "backer_id", nullable = false)
    val backerId: Long,
    @Column(name = "code_hash", nullable = false, length = 64)
    val codeHash: String,
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "expires_at", nullable = false)
    val expiresAt: Date,
    @Column(nullable = false)
    val attempts: Int = 0,
) : AbstractEntity()

interface BackerLinkCodeRepository : JpaRepository<BackerLinkCode, Long> {
    fun findByUserId(userId: Long): BackerLinkCode?
}

/**
 * The badge a reward tier earns (EG-877), set in the admin: the label shown
 * and an icon key the client draws. [rank] orders the backers wall, 1 first.
 */
@Entity
@Table(
    name = "kickstarter_badge_tiers",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_badge_tiers_tier", columnNames = ["tier"])],
)
class BackerBadgeTier(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 120)
    val tier: String,
    @Column(nullable = false, length = 60)
    val label: String,
    @Column(nullable = false, length = 32)
    val icon: String,
    @Column(nullable = false)
    val rank: Int,
) : AbstractEntity()

interface BackerBadgeTierRepository : JpaRepository<BackerBadgeTier, Long>
