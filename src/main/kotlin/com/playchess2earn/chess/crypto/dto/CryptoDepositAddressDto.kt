package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken


/**
 * A deposit address as the client sees it. [supportedTokens] and
 * [confirmationsRequired] let the UI say "send USDT or USDC" and "wait N
 * confirmations" without hard-coding chain facts.
 */
data class CryptoDepositAddressDto(
    val network: CryptoNetwork,
    val address: String,
    val supportedTokens: List<CryptoToken>,
    val confirmationsRequired: Int,
)
