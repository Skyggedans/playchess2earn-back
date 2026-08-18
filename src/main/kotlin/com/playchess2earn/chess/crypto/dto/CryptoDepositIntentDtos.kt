package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoDepositIntentState
import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoToken
import jakarta.validation.constraints.Positive
import java.math.BigDecimal

data class CryptoDepositIntentRequestDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    @field:Positive
    val expectedAmountUsd: BigDecimal,
)

/**
 * One deposit request and everything the wizard draws from it, in a single
 * response — it is polled every few seconds while the screen is open, so a
 * second round trip for the address or the balance would be paid over and over.
 *
 * [state] is derived, never stored. [rejected] rides alongside rather than
 * inside it, so a reorged transfer can be reported without hiding one that
 * survived.
 */
data class CryptoDepositIntentDto(
    val id: Long,
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
    val expectedAmountUsd: BigDecimal,
    val receivedAmountUsd: BigDecimal,
    val state: CryptoDepositIntentState,
    /** At least one transfer against this request failed. A badge, not a state. */
    val rejected: Boolean,
    /**
     * The slowest transfer still waiting — what a progress bar tracks. Equal to
     * [confirmationsRequired] when nothing is pending, so the bar sits full.
     */
    val confirmations: Int,
    val confirmationsRequired: Int,
    val minDepositUsd: BigDecimal,
    /** Empty when this deployment has no explorer for the chain. */
    val explorerTxUrl: String,
    val expiresAt: Long,
    val createdAt: Long?,
    val deposits: List<CryptoDepositDto>,
    /**
     * Arrivals on the same address that matched no request — the wrong token, or
     * after the window closed. Credited like any other; reported so the screen
     * never sits on "waiting" while the balance visibly rises.
     */
    val unmatchedDeposits: List<CryptoDepositDto>,
    /** The balance as it stands, so the credited screen can show the new total. */
    val balanceUsd: BigDecimal,
)
