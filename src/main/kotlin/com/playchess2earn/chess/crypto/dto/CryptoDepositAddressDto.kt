package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import com.fasterxml.jackson.annotation.JsonProperty
import java.math.BigDecimal


/**
 * A deposit address as the client sees it. [supportedTokens] and
 * [confirmationsRequired] let the UI say "send USDT or USDC" and "wait N
 * confirmations" without hard-coding chain facts.
 *
 * [minDepositUsd] is what a deposit request may promise, never a floor on what
 * the chain may deliver — anything that arrives is credited in full.
 */
/**
 * The caller's own deposit cap, carried on the address the form already loads.
 *
 * Nullable and left out when no cap is set, so the ordinary case pays nothing
 * for it. Timestamps are epoch ms.
 */
data class CryptoDepositLimitDto(
    @param:JsonProperty("period") val period: String,
    @param:JsonProperty("capUsd") val capUsd: BigDecimal,
    @param:JsonProperty("usedUsd") val usedUsd: BigDecimal,
    @param:JsonProperty("remainingUsd") val remainingUsd: BigDecimal,
    @param:JsonProperty("resetsAt") val resetsAt: Long,
    @param:JsonProperty("setAt") val setAt: Long?,
)

data class CryptoDepositAddressDto(
    val network: CryptoNetwork,
    val address: String,
    val supportedTokens: List<CryptoToken>,
    val confirmationsRequired: Int,
    val minDepositUsd: BigDecimal,
    /** Null when the caller has set no deposit cap. */
    val responsible: CryptoDepositLimitDto? = null,
)
