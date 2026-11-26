package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.Date

/** One deposit of the player, as the admin reviewing their withdrawal sees it (EG-861). */
data class CryptoFundingDepositDto(
    val id: Long?,
    val network: CryptoNetwork,
    val token: CryptoToken,
    val amount: BigDecimal,
    val amountUsd: BigDecimal,
    val status: CryptoDepositStatus,
    val txHash: String,
    /** The transaction on the public explorer: the admin's own look, independent of every node we use. */
    val explorerUrl: String,
    /** MATCHES, MISMATCH, UNAVAILABLE, or NOT_CONFIGURED for a network with no second source. */
    val secondSource: String,
    val failureReason: String?,
    val createdAt: Date?,
)

data class CryptoWithdrawalFundingDto(
    val withdrawalId: Long,
    val userId: Long,
    val withdrawalUsd: BigDecimal,
    /** What the player's deposits put on their balance; the rest of a balance is winnings. */
    val creditedUsd: BigDecimal,
    /** A second source contradicts one of the deposits today: do not approve before looking. */
    val contradicted: Boolean,
    val deposits: List<CryptoFundingDepositDto>,
)

/**
 * Where the money of a withdrawal waiting for approval came from (EG-861):
 * every deposit of the player, each with its public explorer link and what a
 * second chain source says about it now, asked again rather than remembered.
 */
@Service
class CryptoWithdrawalFunding(
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val cryptoProperties: CryptoProperties,
    private val verifiers: List<CryptoDepositVerifier> = emptyList(),
) {
    @Transactional(readOnly = true)
    fun of(withdrawalId: Long): CryptoWithdrawalFundingDto {
        val withdrawal =
            cryptoWithdrawalRepository
                .findById(withdrawalId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "Withdrawal $withdrawalId not found") }
        val deposits =
            cryptoDepositRepository
                .findAllByUserIdOrderByCreatedAtDesc(withdrawal.user.id!!)
                .map { it to secondSource(it) }

        return CryptoWithdrawalFundingDto(
            withdrawalId = withdrawalId,
            userId = withdrawal.user.id!!,
            withdrawalUsd = withdrawal.amountUsd,
            creditedUsd =
                deposits
                    .filter { (deposit, _) -> deposit.status in CREDITED }
                    .fold(BigDecimal.ZERO) { sum, (deposit, _) -> sum + deposit.amountUsd },
            contradicted = deposits.any { (_, verdict) -> verdict == CryptoDepositVerdict.MISMATCH.name },
            deposits =
                deposits.map { (deposit, verdict) ->
                    CryptoFundingDepositDto(
                        id = deposit.id,
                        network = deposit.network,
                        token = deposit.token,
                        amount = deposit.amount,
                        amountUsd = deposit.amountUsd,
                        status = deposit.status,
                        txHash = deposit.txHash,
                        explorerUrl = cryptoProperties.network(deposit.network).explorerTxUrl.replace("{tx}", deposit.txHash),
                        secondSource = verdict,
                        failureReason = deposit.failureReason,
                        createdAt = deposit.createdAt,
                    )
                },
        )
    }

    private fun secondSource(deposit: CryptoDeposit): String =
        verifiers.firstOrNull { it.network == deposit.network }?.verify(deposit)?.name ?: NOT_CONFIGURED

    private companion object {
        const val NOT_CONFIGURED = "NOT_CONFIGURED"

        /** Money that reached the balance: credited, then swept or on its way. */
        val CREDITED = setOf(CryptoDepositStatus.CREDITED, CryptoDepositStatus.SWEEPING, CryptoDepositStatus.SWEPT)
    }
}
