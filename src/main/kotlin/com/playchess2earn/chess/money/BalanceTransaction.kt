package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Enumerated
import jakarta.persistence.EnumType
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal


/**
 * One immutable, append-only movement of a user's balance — every credit, debit,
 * reserve and release writes a row. The ledger is the audit trail and the source
 * of truth history and reconciliation are rebuilt from; rows are never updated,
 * so there is deliberately no `copy()` (the mutable-money entity is [UserBalance]).
 *
 * [amount] is the signed change to [UserBalance.availableAmount] (+credit /
 * −debit); [balanceAfter] snapshots available once applied, so history replays
 * without re-summing. [referenceType]/[referenceId] is a polymorphic link to the
 * cause ("CryptoDeposit"/id, "CryptoWithdrawal"/id, "LobbyGame"/lobbyId);
 * [referenceId] is a String because it carries both Long crypto ids and String
 * lobby/game ids.
 */
@Entity
@Table(
    name = "balance_transactions",
    indexes = [
        Index(name = "idx_balance_transactions_user", columnList = "user_id, created_at"),
        Index(name = "idx_balance_transactions_reference", columnList = "reference_type, reference_id"),
    ],
)
class BalanceTransaction(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column(nullable = false)
    val currency: String = "USD",

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val type: BalanceTxType,

    @Column(nullable = false)
    val amount: BigDecimal,

    @Column(name = "balance_after", nullable = false)
    val balanceAfter: BigDecimal,

    @Column(name = "reference_type")
    val referenceType: String? = null,

    @Column(name = "reference_id")
    val referenceId: String? = null,
) : AbstractEntity()
