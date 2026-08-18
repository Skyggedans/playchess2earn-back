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
