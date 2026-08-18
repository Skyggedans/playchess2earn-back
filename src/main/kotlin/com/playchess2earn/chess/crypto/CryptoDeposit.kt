package com.playchess2earn.chess.crypto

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
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.*


/**
 * One inbound token transfer to a user's deposit address, created by the deposit
 * monitor. The (network, tx_hash, log_index) uniqueness is the idempotency key:
 * a re-scan (or a second app instance) that re-sees the same Transfer log cannot
 * insert a duplicate.
 *
 * [amount] is the exact on-chain token amount (36,18); [amountUsd] is the USD
 * value frozen at detection (18,4) and never recomputed — correct for a 1:1
 * stablecoin and the audit trail if a volatile token is ever added. [blockHash]
 * is recorded now so a future reorg check needs no migration.
 */
@Entity
@Table(
    name = "crypto_deposits",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_crypto_deposits_tx", columnNames = ["network", "tx_hash", "log_index"]),
    ],
    indexes = [
        Index(name = "idx_crypto_deposits_status", columnList = "status"),
        Index(name = "idx_crypto_deposits_user", columnList = "user_id, created_at"),
    ],
)
class CryptoDeposit(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "address_id", referencedColumnName = "id", nullable = false)
    val address: CryptoAddress,

    /**
     * The deposit intent this transfer was matched to, if any. Nullable and
     * staying nullable — a transfer matching no intent is the ordinary case,
     * not an error. Decided once at detection and never revisited, and never
     * read on the crediting path.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "intent_id", referencedColumnName = "id")
    val intent: CryptoDepositIntent? = null,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,

    @Column(name = "tx_hash", nullable = false)
    val txHash: String,

    @Column(name = "log_index", nullable = false)
    val logIndex: Int,

    @Column(name = "from_address")
    val fromAddress: String? = null,

    @Column(nullable = false, precision = 36, scale = 18)
    val amount: BigDecimal,

    @Column(name = "amount_usd", nullable = false, precision = 18, scale = 4)
    val amountUsd: BigDecimal,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: CryptoDepositStatus = CryptoDepositStatus.DETECTED,

    @Column(nullable = false)
    val confirmations: Int = 0,

    @Column(name = "block_number")
    val blockNumber: Long? = null,

    @Column(name = "block_hash")
    val blockHash: String? = null,

    @Column(name = "sweep_tx_hash")
    val sweepTxHash: String? = null,

    @Column(name = "gas_tx_hash")
    val gasTxHash: String? = null,

    @Column(name = "failure_reason")
    val failureReason: String? = null,
) : AbstractEntity()

fun CryptoDeposit.copy(
    status: CryptoDepositStatus = this.status,
    intent: CryptoDepositIntent? = this.intent,
    confirmations: Int = this.confirmations,
    sweepTxHash: String? = this.sweepTxHash,
    gasTxHash: String? = this.gasTxHash,
    failureReason: String? = this.failureReason,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CryptoDeposit = CryptoDeposit(
    id = this.id,
    user = this.user,
    address = this.address,
    intent = intent,
    network = this.network,
    token = this.token,
    txHash = this.txHash,
    logIndex = this.logIndex,
    fromAddress = this.fromAddress,
    amount = this.amount,
    amountUsd = this.amountUsd,
    status = status,
    confirmations = confirmations,
    blockNumber = this.blockNumber,
    blockHash = this.blockHash,
    sweepTxHash = sweepTxHash,
    gasTxHash = gasTxHash,
    failureReason = failureReason,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
