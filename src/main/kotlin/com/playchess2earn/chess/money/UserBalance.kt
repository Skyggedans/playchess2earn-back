package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import jakarta.persistence.Version
import java.math.BigDecimal
import java.util.*


/**
 * A user's off-chain balance in one currency (only USD today, funded from crypto
 * deposits). This is the one mutable-money row in the system, so it carries an
 * @Version optimistic lock (as does the game row, for the same reason): a
 * deposit credit, a bet reserve and a withdrawal hold can all contend the same
 * row and must not lose an update.
 *
 * [availableAmount] is spendable; [pendingAmount] is held (an open bet reserve or
 * an in-flight withdrawal). Their sum is the user's total custody balance — what
 * reconciliation weighs against on-chain funds.
 */
@Entity
@Table(
    name = "user_balances",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_user_balances_user_currency", columnNames = ["user_id", "currency"]),
    ],
)
class UserBalance(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column(nullable = false)
    val currency: String = "USD",

    @Column(name = "available_amount", nullable = false)
    val availableAmount: BigDecimal = BigDecimal.ZERO,

    @Column(name = "pending_amount", nullable = false)
    val pendingAmount: BigDecimal = BigDecimal.ZERO,

    @Version
    @Column(nullable = false)
    val version: Long = 0,
) : AbstractEntity()

fun UserBalance.copy(
    availableAmount: BigDecimal = this.availableAmount,
    pendingAmount: BigDecimal = this.pendingAmount,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): UserBalance = UserBalance(
    id = this.id,
    user = this.user,
    currency = this.currency,
    availableAmount = availableAmount,
    pendingAmount = pendingAmount,
    version = this.version,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
