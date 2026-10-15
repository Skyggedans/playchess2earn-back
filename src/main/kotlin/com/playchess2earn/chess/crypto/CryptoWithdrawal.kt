package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.math.BigDecimal
import java.util.Date

/**
 * A user's request to withdraw to an external address. Funds are held in
 * [UserBalance.pendingAmount] from REQUESTED (or AWAITING_KYC) and only
 * leave the ledger on COMPLETED; REJECTED/FAILED return the hold, and so does
 * CANCELLED, the owner calling it back while [isCancellable].
 *
 * [approvedBy] is the admin id as a scalar (no FK, matching the repo's
 * cross-module id style). [totalChargeUsd] is what is held on the ledger and
 * [netAmount] is what the chain carries; which of the two equals [amountUsd]
 * depends on [feeMode], and a row keeps the mode it was written under forever.
 * [replacementTxHash] and [nonce] support replace-by-fee on a stuck tx.
 *
 * An ETH withdrawal records [nonce], [txHash] and the signed [rawTx] before
 * the transaction leaves (EG-514), so a send whose answer never came stays
 * PROCESSING with the one transaction it may have put on the chain. One row,
 * one nonce, one hash: it goes back for a new nonce only once another
 * transaction has taken this one's, [resendCount] times at most.
 */
@Entity
@Table(
    name = "crypto_withdrawals",
    indexes = [
        Index(name = "idx_crypto_withdrawals_status", columnList = "status"),
        Index(name = "idx_crypto_withdrawals_user", columnList = "user_id, created_at"),
    ],
)
class CryptoWithdrawal(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,
    @Column(name = "to_address", nullable = false)
    val toAddress: String,
    @Column(nullable = false, precision = 36, scale = 18)
    val amount: BigDecimal,
    @Column(name = "amount_usd", nullable = false, precision = 18, scale = 4)
    val amountUsd: BigDecimal,
    @Column(name = "fee_usd", nullable = false, precision = 18, scale = 4)
    val feeUsd: BigDecimal,
    @Column(name = "total_charge_usd", nullable = false, precision = 18, scale = 4)
    val totalChargeUsd: BigDecimal,
    /**
     * What the sender actually broadcasts. Persisted rather than derived: a
     * request filed under [CryptoWithdrawalFeeMode.ADDED] and sent after the
     * switch would be short by the fee if the sender recomputed it.
     */
    @Column(name = "net_amount", nullable = false, precision = 36, scale = 18)
    val netAmount: BigDecimal,
    @Column(name = "fee_mode", nullable = false)
    @Enumerated(EnumType.STRING)
    val feeMode: CryptoWithdrawalFeeMode = CryptoWithdrawalFeeMode.DEDUCTED,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: CryptoWithdrawalStatus = CryptoWithdrawalStatus.REQUESTED,
    /**
     * Whether a standing [CryptoAutoWithdrawal] instruction filed this request,
     * as opposed to the user submitting it by hand.
     *
     * The whole reason this exists: [reserveForWithdrawal][com.playchess2earn.chess.money.MoneyService.reserveForWithdrawal]
     * is the scheduler's entire idempotency mechanism (the next tick reads a
     * lower balance and files nothing), but both terminal non-COMPLETED
     * outcomes give the reserve back — a rejection and an on-chain failure.
     * Without a way to tell those two apart from a manual withdrawal, neither
     * `reject` nor the processor's `fail` could know to pause the instruction
     * that keeps re-filing the identical request every following tick.
     */
    @Column(name = "filed_by_auto_withdrawal", nullable = false)
    val filedByAutoWithdrawal: Boolean = false,
    @Column(name = "approved_by")
    val approvedBy: Long? = null,
    @Column(name = "rejection_reason")
    val rejectionReason: String? = null,
    /**
     * Why this request did not auto-approve, when something stood in its way.
     *
     * Not a rejection and not a frozen balance — the funds are reserved exactly
     * as they always are. It only records what an admin is being asked to look
     * at, so nobody approves a payout past a fair-play review without knowing
     * one was running.
     */
    @Column(name = "hold_reason")
    val holdReason: String? = null,
    /**
     * When a delayed hold stops applying and the request may approve itself.
     *
     * Null on every other row, including one held for a fair-play review: those
     * wait for a human and have no clock. Only a reputation-band hold sets this —
     * it is what makes "withdrawals held 48 h" a term rather than a queue.
     */
    @Column(name = "auto_approve_after")
    val autoApproveAfter: Date? = null,
    @Column(name = "failure_reason")
    val failureReason: String? = null,
    @Column(name = "tx_hash")
    val txHash: String? = null,
    @Column(name = "replacement_tx_hash")
    val replacementTxHash: String? = null,
    @Column
    val nonce: Long? = null,
    @Column(name = "raw_tx", columnDefinition = "TEXT")
    val rawTx: String? = null,
    @Column(name = "resend_count", nullable = false)
    val resendCount: Int = 0,
    @Column(name = "network_fee", precision = 36, scale = 18)
    val networkFee: BigDecimal? = null,
    @Column(name = "submitted_at")
    val submittedAt: Date? = null,
    /** When the request was approved, by an admin or by itself. */
    @Column(name = "approved_at")
    val approvedAt: Date? = null,
    /** When the payout confirmed on the chain. */
    @Column(name = "completed_at")
    val completedAt: Date? = null,
    /** When the owner called the request back. */
    @Column(name = "cancelled_at")
    val cancelledAt: Date? = null,
    /** When a reviewer took the request up. */
    @Column(name = "review_started_at")
    val reviewStartedAt: Date? = null,
    /** When the request joined the queue for payout. */
    @Column(name = "queued_at")
    val queuedAt: Date? = null,
    /** When an approved identity check released a request that waited for KYC. */
    @Column(name = "kyc_released_at")
    val kycReleasedAt: Date? = null,
) : AbstractEntity() {
    /**
     * Whether the owner may still call this request back and have the money
     * returned to available. The one rule: the cancel enforces it and the DTO
     * reports it, so the client never re-derives it. Every clause must hold:
     *
     * - waiting for a person or for an identity check (REQUESTED or
     *   AWAITING_KYC) — nothing has been decided yet;
     * - [approvedAt] null — only an APPROVED row is ever signed, and every path
     *   into APPROVED stamps it, so a row that was never approved has never had
     *   a transaction made for it;
     * - [resendCount] 0 and [txHash] null — a transaction that died past the
     *   last resend puts the row back in REQUESTED with its tx fields cleared,
     *   so the status cannot tell it from a fresh request. The raw transaction
     *   it signed may still land, and money handed back then would leave twice;
     * - not [filedByAutoWithdrawal] — owner decision: a request filed by the
     *   standing instruction or by a self-exclusion payout is never called back
     *   here. The instruction is switched off in Settings, and a self-exclusion
     *   keeps draining the balance through its standing instruction, which a
     *   pause would stop.
     */
    val isCancellable: Boolean
        get() =
            (status == CryptoWithdrawalStatus.REQUESTED || status == CryptoWithdrawalStatus.AWAITING_KYC) &&
                approvedAt == null &&
                resendCount == 0 &&
                txHash == null &&
                !filedByAutoWithdrawal
}

fun CryptoWithdrawal.copy(
    status: CryptoWithdrawalStatus = this.status,
    approvedBy: Long? = this.approvedBy,
    rejectionReason: String? = this.rejectionReason,
    holdReason: String? = this.holdReason,
    autoApproveAfter: Date? = this.autoApproveAfter,
    failureReason: String? = this.failureReason,
    txHash: String? = this.txHash,
    replacementTxHash: String? = this.replacementTxHash,
    nonce: Long? = this.nonce,
    rawTx: String? = this.rawTx,
    resendCount: Int = this.resendCount,
    networkFee: BigDecimal? = this.networkFee,
    submittedAt: Date? = this.submittedAt,
    approvedAt: Date? = this.approvedAt,
    completedAt: Date? = this.completedAt,
    cancelledAt: Date? = this.cancelledAt,
    reviewStartedAt: Date? = this.reviewStartedAt,
    queuedAt: Date? = this.queuedAt,
    kycReleasedAt: Date? = this.kycReleasedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CryptoWithdrawal =
    CryptoWithdrawal(
        id = this.id,
        user = this.user,
        network = this.network,
        token = this.token,
        toAddress = this.toAddress,
        amount = this.amount,
        amountUsd = this.amountUsd,
        feeUsd = this.feeUsd,
        totalChargeUsd = this.totalChargeUsd,
        netAmount = this.netAmount,
        feeMode = this.feeMode,
        filedByAutoWithdrawal = this.filedByAutoWithdrawal,
        status = status,
        approvedBy = approvedBy,
        rejectionReason = rejectionReason,
        holdReason = holdReason,
        autoApproveAfter = autoApproveAfter,
        failureReason = failureReason,
        txHash = txHash,
        replacementTxHash = replacementTxHash,
        nonce = nonce,
        rawTx = rawTx,
        resendCount = resendCount,
        networkFee = networkFee,
        submittedAt = submittedAt,
        approvedAt = approvedAt,
        completedAt = completedAt,
        cancelledAt = cancelledAt,
        reviewStartedAt = reviewStartedAt,
        queuedAt = queuedAt,
        kycReleasedAt = kycReleasedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
