package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken

/**
 * One network the wallet currently accepts. The client lists these instead of
 * hard-coding the chains, so a deployment with only ETH turned on never offers
 * TRX (asking for a disabled network is a 400).
 */
data class CryptoNetworkDto(
    val network: CryptoNetwork,
    val supportedTokens: List<CryptoToken>,
    val confirmationsRequired: Int,
)
