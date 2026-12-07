package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository

/**
 * A creator in the Kickstarter partner program (EG-874). Their tags are
 * [KickstarterRefTag] rows pointing back here; the application form's fields,
 * the review and the payout arrive with the program itself (EG-875).
 */
@Entity
@Table(
    name = "kickstarter_influencers",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_influencers_email", columnNames = ["email"])],
)
class Influencer(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(nullable = false, length = 60)
    val nickname: String,
    /** Trimmed and lowercased. */
    @Column(nullable = false, length = 254)
    val email: String,
    @Column(nullable = false, length = 16)
    @Enumerated(EnumType.STRING)
    val status: InfluencerStatus = InfluencerStatus.PENDING,
) : AbstractEntity()

enum class InfluencerStatus {
    PENDING,
    APPROVED,
    REJECTED,
}

interface InfluencerRepository : JpaRepository<Influencer, Long>
