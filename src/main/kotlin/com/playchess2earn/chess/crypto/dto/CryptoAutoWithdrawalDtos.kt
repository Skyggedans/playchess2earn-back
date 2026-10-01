package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoPayoutAddress
import com.playchess2earn.chess.crypto.CryptoToken
import jakarta.validation.constraints.Digits
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal

data class CryptoPayoutAddressDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
)

fun CryptoPayoutAddress.toDto(): CryptoPayoutAddressDto = CryptoPayoutAddressDto(network = network, token = token, address = address)

data class CryptoAutoWithdrawalRequestDto(
    val enabled: Boolean,
    // Matches the column's numeric(18,2): a threshold carrying sub-cent
    // precision (e.g. 5.005) is not a value the ledger can hold — reserving
    // its excess rounds available and pending independently, minting a cent
    // of residue on every trigger. Rejected here rather than silently rounded,
    // so a player never has their stated threshold quietly changed for them.
    @field:Digits(integer = 16, fraction = 2)
    val thresholdUsd: BigDecimal,
    val network: CryptoNetwork,
    val token: CryptoToken,
    // Held like a withdrawal's destination: switching the instruction off
    // stores the address unchecked (EG-500).
    @field:NotBlank
    @field:Size(max = 64, message = "length")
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
