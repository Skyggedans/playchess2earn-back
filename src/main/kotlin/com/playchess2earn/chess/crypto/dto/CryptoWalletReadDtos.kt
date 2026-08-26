package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoDeposit
import com.playchess2earn.chess.crypto.CryptoDepositStatus
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTxType
import java.math.BigDecimal

/**
 * The user's off-chain USD balance, in the three buckets the wallet popover
 * draws: spendable, staked in live games, and filed for withdrawal.
 *
 * [pendingUsd] is kept as the sum of the last two — it is what the balance row
 * holds and what older clients read. [escrowUsd] is derived by subtraction
 * rather than replayed from the ledger, so the three always add up to the
 * balance row exactly; the ledger only supplies [escrowStakeCount].
 */
data class CryptoBalanceDto(
    val availableUsd: BigDecimal,
    val pendingUsd: BigDecimal,
    val escrowUsd: BigDecimal,
    val escrowStakeCount: Int,
    val pendingWithdrawalUsd: BigDecimal,
    val pendingWithdrawalCount: Int,
    val currency: String,
)

/** One ledger movement for the Balance tab's transaction list (createdAt = epoch millis). */
data class CryptoTransactionDto(
    val type: BalanceTxType,
    val amount: BigDecimal,
    val balanceAfter: BigDecimal,
    val referenceType: String?,
    val referenceId: String?,
    val createdAt: Long?,
)

/** One inbound deposit for the Wallet tab's history table. */
data class CryptoDepositDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val amount: BigDecimal,
    val amountUsd: BigDecimal,
    val status: CryptoDepositStatus,
    val txHash: String,
    val confirmations: Int,
    val createdAt: Long?,
)

fun BalanceTransaction.toWalletDto(): CryptoTransactionDto =
    CryptoTransactionDto(
        type = type,
        amount = amount,
        balanceAfter = balanceAfter,
        referenceType = referenceType,
        referenceId = referenceId,
        createdAt = createdAt?.time,
    )

fun CryptoDeposit.toWalletDto(): CryptoDepositDto =
    CryptoDepositDto(
        network = network,
        token = token,
        amount = amount,
        amountUsd = amountUsd,
        status = status,
        txHash = txHash,
        confirmations = confirmations,
        createdAt = createdAt?.time,
    )
