package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.playchess2earn.chess.crypto.CryptoWithdrawal
import com.playchess2earn.chess.crypto.CryptoWithdrawalFeeMode
import com.playchess2earn.chess.crypto.CryptoWithdrawalStatus
import jakarta.validation.constraints.NotBlank
import java.math.BigDecimal

data class CryptoWithdrawalRequestDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    @field:NotBlank
    val toAddress: String,
    val amount: BigDecimal,
)

data class CryptoWithdrawalRejectDto(
    @field:NotBlank
    val reason: String,
)

/**
 * One withdrawal as its owner sees it — enough to draw the status timeline
 * without a second call.
 *
 * [underReview] and [heldUntil] say that a request is waiting on something and
 * which kind of wait it is; the hold's *reason* is deliberately absent. A hold
 * can be a fair-play review, and the fair-play engine's output is never public
 * — the honest thing to show the user is that a person is looking, not what
 * they were asked to look at.
 */
data class CryptoWithdrawalDto(
    val id: Long,
    val network: CryptoNetwork,
    val token: CryptoToken,
    val toAddress: String,
    val amount: BigDecimal,
    val feeUsd: BigDecimal,
    val totalChargeUsd: BigDecimal,
    val netAmount: BigDecimal,
    val feeMode: CryptoWithdrawalFeeMode,
    val status: CryptoWithdrawalStatus,
    val txHash: String?,
    val rejectionReason: String?,
    /**
     * Why a broadcast attempt did not land — an on-chain revert, a stuck nonce.
     * Distinct from [rejectionReason], which is a person refusing the request;
     * a failure is the chain refusing it, and the two are never both set.
     */
    val failureReason: String?,
    val createdAt: Long?,
    /** When the transaction was broadcast — the timeline's "sent" moment. */
    val submittedAt: Long?,
    /** Held for a human to look at, with no clock on it. */
    val underReview: Boolean,
    /** When a timed hold stops applying, for the holds that do have a clock. */
    val heldUntil: Long?,
)

fun CryptoWithdrawal.toDto(): CryptoWithdrawalDto =
    CryptoWithdrawalDto(
        id = id!!,
        network = network,
        token = token,
        toAddress = toAddress,
        amount = amount,
        feeUsd = feeUsd,
        totalChargeUsd = totalChargeUsd,
        netAmount = netAmount,
        feeMode = feeMode,
        status = status,
        txHash = txHash,
        rejectionReason = rejectionReason,
        failureReason = failureReason,
        createdAt = createdAt?.time,
        submittedAt = submittedAt?.time,
        underReview = holdReason != null && autoApproveAfter == null,
        heldUntil = autoApproveAfter?.time,
    )

/**
 * What a withdrawal would cost, before one is filed.
 *
 * Reports a refusal instead of throwing it: a form that 400s while the amount is
 * still being typed flickers, so an amount that cannot go through comes back as
 * [valid] false with a [rejectionReason], not as an error.
 *
 * [availableUsd] and [maxAmountUsd] are advisory. Funds are checked by the ledger
 * at submission and can change between a quote and a send, so the quote can never
 * be the gate — it is what the form draws, not what the server trusts.
 */
data class CryptoWithdrawalQuoteDto(
    val network: CryptoNetwork,
    val withdrawalsEnabled: Boolean,
    val feeUsd: BigDecimal,
    val minAmountUsd: BigDecimal,
    val dailyLimitUsd: BigDecimal,
    val dailyRemainingUsd: BigDecimal,
    val availableUsd: BigDecimal,
    /** What a "max" control should fill in: the lower of the balance and the limit. */
    val maxAmountUsd: BigDecimal,
    /** Echo of the requested amount, absent when the client only asked for the limits. */
    val amountUsd: BigDecimal?,
    /** What the chain would carry. Absent for the same reason as [amountUsd]. */
    val netAmountUsd: BigDecimal?,
    val valid: Boolean,
    val rejectionReason: String?,
    /**
     * The machine-readable reason, where there is one. A client that has to act
     * differently — send somebody to verify their identity rather than just
     * print a sentence — branches on THIS; [rejectionReason] is copy and is
     * free to be reworded. Absent for the refusals that carry no code.
     */
    val rejectionCode: String? = null,
)
