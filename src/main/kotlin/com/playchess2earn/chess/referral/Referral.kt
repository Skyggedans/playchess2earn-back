package com.playchess2earn.chess.referral

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.math.BigDecimal
import java.util.*

/**
 * One attributed invitee, and — once they turn [ReferralStatus.ACTIVE] — the
 * referrer's reward and the invitee's welcome bonus.
 *
 * [rewardAmount], [friendBonusAmount], [activatedAt] and [availableAt] stay null
 * until the invitee finishes their first paid game. [availableAt] is stamped
 * then, from [ReferralProperties.clearingWindow]; once it passes, the payout job
 * credits the reward to the referrer and the bonus to the invitee's wallet
 * balance and stamps [creditedAt] (so each referral pays out at most once). The
 * amounts are frozen at activation, so a later config change cannot retroactively
 * move a reward already promised.
 */
@Entity
@Table(
    name = "referrals",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_referrals_invitee", columnNames = ["invitee_id"]),
    ],
    indexes = [
        Index(name = "idx_referrals_referrer", columnList = "referrer_id, created_at"),
        Index(name = "idx_referrals_active_month", columnList = "status, activated_at"),
    ],
)
class Referral(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "referrer_id", referencedColumnName = "id", nullable = false)
    val referrer: User,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invitee_id", referencedColumnName = "id", nullable = false)
    val invitee: User,
    /** The code as used, kept even if the referrer's code were ever reissued. */
    @Column(nullable = false)
    val code: String,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: ReferralStatus = ReferralStatus.JOINED,
    @Column(name = "reward_amount")
    val rewardAmount: BigDecimal? = null,
    @Column(name = "activated_at")
    @Temporal(TemporalType.TIMESTAMP)
    val activatedAt: Date? = null,
    /** When [rewardAmount] stops clearing and counts as available. */
    @Column(name = "available_at")
    @Temporal(TemporalType.TIMESTAMP)
    val availableAt: Date? = null,
    /** The invitee's welcome bonus, frozen at activation, paid to them on clearing. */
    @Column(name = "friend_bonus_amount")
    val friendBonusAmount: BigDecimal? = null,
    /** When the reward + bonus were paid into the wallet ledger (each referral pays out once). */
    @Column(name = "credited_at")
    @Temporal(TemporalType.TIMESTAMP)
    val creditedAt: Date? = null,
) : AbstractEntity()

fun Referral.copy(
    referrer: User = this.referrer,
    invitee: User = this.invitee,
    code: String = this.code,
    status: ReferralStatus = this.status,
    rewardAmount: BigDecimal? = this.rewardAmount,
    activatedAt: Date? = this.activatedAt,
    availableAt: Date? = this.availableAt,
    friendBonusAmount: BigDecimal? = this.friendBonusAmount,
    creditedAt: Date? = this.creditedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): Referral =
    Referral(
        id = this.id,
        referrer = referrer,
        invitee = invitee,
        code = code,
        status = status,
        rewardAmount = rewardAmount,
        activatedAt = activatedAt,
        availableAt = availableAt,
        friendBonusAmount = friendBonusAmount,
        creditedAt = creditedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
