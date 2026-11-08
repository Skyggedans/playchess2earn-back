package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.playchess2earn.chess.crypto.CryptoWithdrawal
import com.playchess2earn.chess.crypto.CryptoWithdrawalFeeMode
import com.playchess2earn.chess.crypto.CryptoWithdrawalStatus
import com.playchess2earn.chess.shared.kyc.KycStatus
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal

data class CryptoWithdrawalRequestDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    // No address on either network is longer than 44 characters; 64 is the
    // width V37 declared. Past 255 the request failed with a 409 after the
    // e-mail code had been spent (EG-500).
    @field:NotBlank
    @field:Size(max = 64, message = "length")
    val toAddress: String,
    // Whole cents, as the balance holds them: a fraction of a cent is refused
    // by the hold anyway, but only after the e-mail code is spent (EG-692).
    @field:Digits(integer = 16, fraction = 2)
    val amount: BigDecimal,
    /**
     * The six digits from the confirmation e-mail.
     *
     * Nullable with a default so a client that predates the feature still
     * deserialises. Whether a null is acceptable is
     * `crypto.withdrawal.confirmation.enabled`'s decision, not Jackson's.
     */
    val confirmationCode: String? = null,
    /**
     * File it to wait for the identity check rather than be refused for the
     * lack of one (EG-587). Honoured only when the one thing in the way is the
     * no-verification allowance: the request is then reserved as AWAITING_KYC
     * and goes out by itself once the check is approved. Any other refusal
     * stands, flag or no flag.
     */
    val awaitVerification: Boolean = false,
)

data class CryptoWithdrawalRejectDto(
    /** Shown to the player; held to its column's width (EG-500). */
    @field:NotBlank
    @field:Size(max = 255, message = "length")
    val reason: String,
)

/**
 * One withdrawal as its owner sees it — enough to draw the status timeline
 * without a second call.
 *
 * [underReview] and [heldUntil] say that a request is waiting on a hold and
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
    /** Held for a human to look at, with no clock on it. Only ever while REQUESTED. */
    val underReview: Boolean,
    /** When a timed hold stops applying, for the holds that do have a clock. Only ever while REQUESTED. */
    val heldUntil: Long?,
    /** When it became APPROVED: the "Processing" step's time. */
    val approvedAt: Long?,
    /** When it became COMPLETED: the "Credited" step's time. */
    val completedAt: Long?,
    /** When the owner called it back. */
    val cancelledAt: Long?,
    /** When the current manual hold began: the "Quick manual check" step's time. */
    val reviewStartedAt: Long?,
    /** When an approved identity check released a request that waited for it. */
    val kycReleasedAt: Long?,
    /** How many hours a manual review usually takes. */
    val reviewEtaHours: Int,
    /**
     * Its place among the requests waiting for a person, of every user, by the
     * time each joined the queue: 1 is next. Null when it is not waiting for a
     * person. A held request is outside the queue: it has no place and pushes
     * nobody back.
     */
    val queuePosition: Int? = null,
    /**
     * Whether the owner may cancel it now. The server's verdict, by the very
     * rule the cancel enforces ([CryptoWithdrawal.isCancellable]), so the
     * client never has to work out whether a request was approved or sent.
     */
    val cancellable: Boolean,
)

fun CryptoWithdrawal.toDto(
    reviewEtaHours: Int,
    queuePosition: Int? = null,
): CryptoWithdrawalDto =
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
        // Only a request waiting for a person can be waiting on a hold. The
        // hold stays on the row once the request is decided, and read then it
        // would describe a wait that is over ("Talk to a human" on a cancelled
        // request). One waiting for the identity check has had no hold looked at.
        underReview = status == CryptoWithdrawalStatus.REQUESTED && holdReason != null && autoApproveAfter == null,
        heldUntil = if (status == CryptoWithdrawalStatus.REQUESTED) autoApproveAfter?.time else null,
        approvedAt = approvedAt?.time,
        completedAt = completedAt?.time,
        cancelledAt = cancelledAt?.time,
        reviewStartedAt = reviewStartedAt?.time,
        kycReleasedAt = kycReleasedAt?.time,
        reviewEtaHours = reviewEtaHours,
        queuePosition = queuePosition,
        cancellable = isCancellable,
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
    /** Whether a person has read this account's documents and accepted them. */
    val verified: Boolean = false,
    /**
     * Where the account stands in that process, so a panel can say "we're
     * looking" rather than offering to verify somebody who already submitted.
     */
    val verificationStatus: KycStatus = KycStatus.NOT_STARTED,
    /**
     * True only when THIS amount is refused because of the allowance.
     *
     * The one signal that turns the button into "verify your identity". Never
     * true for any other refusal, so a panel cannot send somebody off to fix the
     * wrong thing.
     */
    val verificationRequired: Boolean = false,
    /**
     * The lifetime cap, what has gone against it, and what is left.
     *
     * All three are null — and so, under NON_NULL, absent from the JSON
     * entirely — when the allowance is not enforced. Their absence IS the "not
     * enforced" signal; a client that sees no allowance draws no allowance line,
     * and no separate feature flag has to travel with them.
     */
    val unverifiedAllowanceUsd: BigDecimal? = null,
    val unverifiedUsedUsd: BigDecimal? = null,
    /** What is still withdrawable without verifying — the "withdraw $80 anyway" figure. */
    val unverifiedRemainingUsd: BigDecimal? = null,
    /** The next UTC midnight: when the window [dailyRemainingUsd] counts from starts over. */
    val dailyResetsAt: Long,
)

/**
 * A code is on its way, and what the client may do about it.
 *
 * Carries no digits and no address of record: [sentTo] is masked so a screen can
 * say where to look without restating the address to anybody reading over a
 * shoulder. [toString] is overridden for the same reason.
 */
data class CryptoWithdrawalCodeDto(
    val sentTo: String,
    val expiresAt: Long,
    val resendAvailableAt: Long,
    val codeLength: Int,
    val attemptsAllowed: Int,
) {
    override fun toString() = "CryptoWithdrawalCodeDto(expiresAt=$expiresAt)"
}
