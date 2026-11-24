package com.playchess2earn.chess.money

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
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/** Where a bonus stands on its way to the player's withdrawable balance. */
enum class BonusGrantStatus {
    /** Held: the wagering it asks for has not been staked yet. */
    ACTIVE,

    /** Its wagering was met and its amount reached available as [BalanceTxType.PROMO_BONUS]. */
    CONVERTED,

    /**
     * Voided at [BonusGrant.expiresAt] with its wagering unmet. Nothing is
     * taken back, because nothing was ever given: a held grant wrote no ledger
     * row, so voiding it writes none either.
     */
    EXPIRED,
}

/**
 * One bonus a player was given and cannot withdraw yet (EG-815) — the bonus
 * balance.
 *
 * A bonus is not available money: it is never staked, never escrowed and never
 * counted in `user_balances`, so nothing about custody, settlement or
 * reconciliation changes while it is held. The player's own staking works it
 * off: every staked round that settles adds its stake to [wagered], oldest
 * grant first, and once [wagered] reaches [wageringRequired] the [amount] is
 * credited to available as one [BalanceTxType.PROMO_BONUS] ledger row and the
 * grant is [BonusGrantStatus.CONVERTED]. From there it is ordinary money, and
 * withdrawing it asks for KYC exactly as any withdrawal does.
 *
 * [referenceType]/[referenceId] name what paid it — a promotion prize today —
 * and are unique, so granting the same prize twice hands back the first grant.
 */
@Entity
@Table(
    name = "bonus_grants",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_bonus_grants_reference", columnNames = ["reference_type", "reference_id"]),
    ],
    indexes = [
        Index(name = "idx_bonus_grants_user_status", columnList = "user_id, status, created_at"),
        Index(name = "idx_bonus_grants_expiry", columnList = "status, expires_at"),
    ],
)
class BonusGrant(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Column(nullable = false, precision = 38, scale = 2)
    val amount: BigDecimal,
    /** [amount] times the wagering multiplier it was granted with; zero converts at once. */
    @Column(name = "wagering_required", nullable = false, precision = 38, scale = 2)
    val wageringRequired: BigDecimal,
    /** Stakes counted against it so far, never past [wageringRequired]. */
    @Column(nullable = false, precision = 38, scale = 2)
    val wagered: BigDecimal = BigDecimal.ZERO,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    val status: BonusGrantStatus = BonusGrantStatus.ACTIVE,
    @Column(name = "reference_type", nullable = false, length = 64)
    val referenceType: String,
    @Column(name = "reference_id", nullable = false, length = 64)
    val referenceId: String,
    @Column(name = "converted_at")
    val convertedAt: Instant? = null,
    /** When an unconverted grant is voided; null = never. */
    @Column(name = "expires_at")
    val expiresAt: Instant? = null,
) : AbstractEntity() {
    /** What is still to be staked before it converts. */
    val wageringLeft: BigDecimal
        get() = wageringRequired.subtract(wagered).max(BigDecimal.ZERO)

    fun isExpiredAt(now: Instant): Boolean = expiresAt != null && !now.isBefore(expiresAt)
}

fun BonusGrant.copy(
    wagered: BigDecimal = this.wagered,
    status: BonusGrantStatus = this.status,
    convertedAt: Instant? = this.convertedAt,
    createdAt: Date? = this.createdAt,
): BonusGrant =
    BonusGrant(
        id = this.id,
        userId = this.userId,
        amount = this.amount,
        wageringRequired = this.wageringRequired,
        wagered = wagered,
        status = status,
        referenceType = this.referenceType,
        referenceId = this.referenceId,
        convertedAt = convertedAt,
        expiresAt = this.expiresAt,
    ).apply {
        this.createdAt = createdAt
    }
