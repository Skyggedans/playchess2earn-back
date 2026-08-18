package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Reads and writes a user's standing auto-withdrawal instruction, and decides
 * what a tick of the scheduler should file for them.
 *
 * It owns no money logic: filing goes through [CryptoWithdrawalService.create],
 * which is where the minimum, the rolling daily limit, the fund reservation and
 * the fair-play payout hold already live.
 */
@Service
class CryptoAutoWithdrawalService(
    private val cryptoProperties: CryptoProperties,
    private val cryptoAutoWithdrawalRepository: CryptoAutoWithdrawalRepository,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val cryptoWithdrawalService: CryptoWithdrawalService,
    private val moneyService: MoneyService,
    private val eventPublisher: ApplicationEventPublisher,
) {
    // The auto-withdrawal repository, the money service and the publisher are
    // not used until Tasks 3, 4 and 7. They are declared now so the test
    // fixture built in this task compiles unchanged for the rest of the plan.

    /** Destinations this user has already been paid out to, deduplicated. */
    @Transactional(readOnly = true)
    fun payoutAddresses(user: User): List<CryptoPayoutAddress> =
        cryptoWithdrawalRepository
            .findAllByUserIdAndStatus(user.id!!, CryptoWithdrawalStatus.COMPLETED)
            .map { CryptoPayoutAddress(it.network, it.token, it.toAddress) }
            .distinct()
}
