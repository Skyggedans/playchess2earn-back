package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * The withdrawal state machine. `create` reserves the funds (available → pending)
 * and either auto-approves under the threshold or leaves the request for an admin;
 * `reject` refunds the hold. Every transition is status-guarded so a re-run cannot
 * double-move funds. The actual on-chain send and settlement happen later in
 * [CryptoWithdrawalProcessor].
 *
 * Stablecoins are 1:1, so the requested token [CryptoWithdrawalRequestDto.amount]
 * is also its USD value; the total held is amount + a flat fee.
 */
@Service
class CryptoWithdrawalService(
    private val cryptoProperties: CryptoProperties,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val moneyService: MoneyService,
) {
    @Transactional
    fun create(
        user: User,
        dto: CryptoWithdrawalRequestDto,
    ): CryptoWithdrawal {
        val config = cryptoProperties.withdrawal

        if (!config.enabled) throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Withdrawals are disabled")
        if (!cryptoProperties.network(dto.network).enabled) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Network ${dto.network} is not enabled")
        }
        if (dto.amount <= BigDecimal.ZERO) throw ApiException(HttpStatus.BAD_REQUEST, "Amount must be positive")

        val amountUsd = dto.amount
        val totalCharge = amountUsd.add(config.feeUsd)

        enforceDailyLimit(user, amountUsd)
        moneyService.reserveForWithdrawal(user, totalCharge)

        val autoApprove = amountUsd < config.autoApproveThresholdUsd && amountUsd < config.manualApprovalCeilingUsd

        return cryptoWithdrawalRepository.save(
            CryptoWithdrawal(
                user = user,
                network = dto.network,
                token = dto.token,
                toAddress = dto.toAddress,
                amount = dto.amount,
                amountUsd = amountUsd,
                feeUsd = config.feeUsd,
                totalChargeUsd = totalCharge,
                status = if (autoApprove) CryptoWithdrawalStatus.APPROVED else CryptoWithdrawalStatus.REQUESTED,
            ),
        )
    }

    @Transactional
    fun approve(
        id: Long,
        adminId: Long,
    ): CryptoWithdrawal {
        val withdrawal = load(id)

        if (withdrawal.status != CryptoWithdrawalStatus.REQUESTED) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Withdrawal is not awaiting approval")
        }

        // Re-check the invariant: a queued request must not breach a limit that
        // later requests already consumed. It is already counted, so add 0.
        enforceDailyLimit(withdrawal.user, BigDecimal.ZERO)

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(status = CryptoWithdrawalStatus.APPROVED, approvedBy = adminId),
        )
    }

    @Transactional
    fun reject(
        id: Long,
        adminId: Long,
        reason: String,
    ): CryptoWithdrawal {
        val withdrawal = load(id)

        if (withdrawal.status != CryptoWithdrawalStatus.REQUESTED && withdrawal.status != CryptoWithdrawalStatus.APPROVED) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Withdrawal cannot be rejected")
        }

        moneyService.releaseWithdrawal(withdrawal.user, withdrawal.totalChargeUsd)

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.REJECTED,
                rejectionReason = reason,
                approvedBy = adminId,
            ),
        )
    }

    fun history(user: User): List<CryptoWithdrawal> = cryptoWithdrawalRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)

    fun pending(status: CryptoWithdrawalStatus): List<CryptoWithdrawal> = cryptoWithdrawalRepository.findAllByStatus(status)

    private fun enforceDailyLimit(
        user: User,
        additionalUsd: BigDecimal,
    ) {
        val since = Date.from(Instant.now().truncatedTo(ChronoUnit.DAYS))
        val used = cryptoWithdrawalRepository.sumAmountUsdSince(user.id!!, DAILY_LIMIT_STATUSES, since)

        if (used.add(additionalUsd) > cryptoProperties.withdrawal.dailyLimitUsd) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Daily withdrawal limit exceeded")
        }
    }

    private fun load(id: Long): CryptoWithdrawal =
        cryptoWithdrawalRepository
            .findById(id)
            .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "Withdrawal $id not found") }

    companion object {
        private val DAILY_LIMIT_STATUSES =
            listOf(
                CryptoWithdrawalStatus.REQUESTED,
                CryptoWithdrawalStatus.APPROVED,
                CryptoWithdrawalStatus.PROCESSING,
                CryptoWithdrawalStatus.COMPLETED,
            )
    }
}
