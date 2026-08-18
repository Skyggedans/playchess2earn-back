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
    val createdAt: Long?,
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
        createdAt = createdAt?.time,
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
)
