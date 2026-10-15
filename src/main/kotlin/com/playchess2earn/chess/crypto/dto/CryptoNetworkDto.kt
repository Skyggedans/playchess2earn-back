package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import java.math.BigDecimal

/**
 * One network the wallet currently accepts. The client lists these instead of
 * hard-coding the chains, so a deployment with only ETH turned on never offers
 * TRX (asking for a disabled network is a 400).
 *
 * Carries only facts that do not depend on who is asking, so the deposit screen
 * can use it without paying for a balance read. Anything per-user — what is left
 * of today's limit, what a specific amount would net — comes from the withdrawal
 * quote instead.
 *
 * The withdrawal fee is flat and chain-independent today, but it is reported per
 * network so making it per-chain later is a server change alone.
 */
data class CryptoNetworkDto(
    val network: CryptoNetwork,
    val supportedTokens: List<CryptoToken>,
    val confirmationsRequired: Int,
    val withdrawalFeeUsd: BigDecimal,
    /** Already raised above the fee — the client can compare against it directly. */
    val minWithdrawalUsd: BigDecimal,
    val dailyWithdrawalLimitUsd: BigDecimal,
    /** Empty when this deployment has no explorer for the chain. */
    val explorerTxUrl: String,
    /** Minutes a payout takes on this chain once it is sent: the network's time, not the review queue's. */
    val withdrawalEtaMinutes: Int,
)
