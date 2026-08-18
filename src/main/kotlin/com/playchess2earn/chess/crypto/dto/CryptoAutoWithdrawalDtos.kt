package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoPayoutAddress
import com.playchess2earn.chess.crypto.CryptoToken
import jakarta.validation.constraints.NotBlank
import java.math.BigDecimal

data class CryptoPayoutAddressDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
)

fun CryptoPayoutAddress.toDto(): CryptoPayoutAddressDto = CryptoPayoutAddressDto(network = network, token = token, address = address)

data class CryptoAutoWithdrawalRequestDto(
    val enabled: Boolean,
    val thresholdUsd: BigDecimal,
    val network: CryptoNetwork,
    val token: CryptoToken,
    @field:NotBlank
    val toAddress: String,
)

/**
 * The stored instruction plus everything the form needs to draw itself without
 * a second round trip: the floor it must clear, and the only destinations the
 * server would accept.
 */
data class CryptoAutoWithdrawalDto(
    val enabled: Boolean,
    val thresholdUsd: BigDecimal?,
    val network: CryptoNetwork?,
    val token: CryptoToken?,
    val toAddress: String?,
    val minThresholdUsd: BigDecimal,
    val availableAddresses: List<CryptoPayoutAddressDto>,
)
