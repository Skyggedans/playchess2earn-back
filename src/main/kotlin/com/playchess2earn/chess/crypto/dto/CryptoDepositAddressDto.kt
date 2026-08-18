package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import java.math.BigDecimal


/**
 * A deposit address as the client sees it. [supportedTokens] and
 * [confirmationsRequired] let the UI say "send USDT or USDC" and "wait N
 * confirmations" without hard-coding chain facts.
 *
 * [minDepositUsd] is what a deposit request may promise, never a floor on what
 * the chain may deliver — anything that arrives is credited in full.
 */
data class CryptoDepositAddressDto(
    val network: CryptoNetwork,
    val address: String,
    val supportedTokens: List<CryptoToken>,
    val confirmationsRequired: Int,
    val minDepositUsd: BigDecimal,
)
