package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.AutoWithdrawalFiledEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode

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
    private val walletLockGuard: CryptoWalletLockGuard,
) {
    /** Destinations this user has already been paid out to, deduplicated. */
    @Transactional(readOnly = true)
    fun payoutAddresses(user: User): List<CryptoPayoutAddress> =
        cryptoWithdrawalRepository
            .findAllByUserIdAndStatus(user.id!!, CryptoWithdrawalStatus.COMPLETED)
            .map { CryptoPayoutAddress(it.network, it.token, it.toAddress) }
            .distinct()

    /** This user's instruction, or null if they have never set one. */
    @Transactional(readOnly = true)
    fun find(user: User): CryptoAutoWithdrawal? = cryptoAutoWithdrawalRepository.findByUserId(user.id!!)

    /** The lowest threshold that can be set — a smaller float than this is not reachable anyway. */
    fun minThresholdUsd(): BigDecimal = cryptoWithdrawalService.minAmountUsd(cryptoProperties.withdrawal)

    /**
     * Stores the instruction, replacing any existing one.
     *
     * A disabled instruction is stored without checking the destination: turning
     * the feature off must never be blocked by a destination that has since
     * stopped qualifying.
     */
    @IgnorableReturnValue
    @Transactional
    fun save(
        user: User,
        enabled: Boolean,
        thresholdUsd: BigDecimal,
        network: CryptoNetwork,
        token: CryptoToken,
        toAddress: String,
    ): CryptoAutoWithdrawal {
        val normalizedThresholdUsd =
            if (enabled) {
                // The column is numeric(18,2), matching the ledger's own
                // precision. A threshold with more than two decimal digits
                // (e.g. 5.005, reachable from a plain money input) computes an
                // excess like 94.9950, and reserveForWithdrawal writes that
                // into available/pending columns that round independently —
                // minting a cent of residue on every trigger. Rejected rather
                // than silently rounded, so what gets stored is never a value
                // the caller did not actually ask for.
                val normalized =
                    try {
                        thresholdUsd.setScale(2, RoundingMode.UNNECESSARY)
                    } catch (e: ArithmeticException) {
                        throw ApiException(HttpStatus.BAD_REQUEST, "Threshold cannot carry sub-cent precision")
                    }

                val minimum = minThresholdUsd()

                if (normalized < minimum) {
                    throw ApiException(HttpStatus.BAD_REQUEST, "Minimum threshold is $minimum")
                }

                if (!cryptoProperties.network(network).enabled) {
                    throw ApiException(HttpStatus.BAD_REQUEST, "Network $network is not enabled")
                }

                // No scheduler passes an identity check, so an instruction that
                // could only ever be refused is not taken (EG-843).
                cryptoWithdrawalService.requireIdentityFor(user, normalized, CryptoWithdrawalOrigin.AUTO_INSTRUCTION)

                val destination = CryptoPayoutAddress(network, token, toAddress)

                if (destination !in payoutAddresses(user)) {
                    throw ApiException(
                        HttpStatus.BAD_REQUEST,
                        "Auto-withdrawal can only pay out to an address you have already been paid out to",
                    )
                }

                normalized
            } else {
                null
            }

        val existing = cryptoAutoWithdrawalRepository.findByUserId(user.id!!)

        // Disabling must never fail on a value the user is not setting. The column
        // refuses a non-positive threshold and the client sends 0 for an empty field,
        // so a disable request keeps the stored threshold rather than the caller's —
        // otherwise the off switch 400s and the instruction stays live.
        val threshold = normalizedThresholdUsd ?: existing?.thresholdUsd ?: minThresholdUsd()

        return cryptoAutoWithdrawalRepository.save(
            CryptoAutoWithdrawal(
                id = existing?.id,
                user = user,
                enabled = enabled,
                thresholdUsd = threshold,
                network = network,
                token = token,
                toAddress = toAddress,
            ),
        )
    }

    /**
     * Files this instruction's withdrawal if one is due, or returns null.
     *
     * Every refusal beyond "nothing is due" belongs to [CryptoWithdrawalService.create]
     * — the daily limit, the fair-play hold, a disabled service or network, and
     * the funds themselves. None of them is re-implemented here, so the two
     * paths can never drift apart.
     *
     * A successful filing publishes [AutoWithdrawalFiledEvent] so the owner is
     * told — money that moves on a schedule with nobody watching must still say
     * so.
     *
     * A BANNED owner's instruction files nothing (EG-782): a ban closes the
     * wallet's way out, and a schedule must not reopen it. The instruction is
     * kept, so lifting the ban brings it back as it was.
     */
    @Transactional
    fun runFor(instruction: CryptoAutoWithdrawal): CryptoWithdrawal? {
        if (!instruction.enabled) return null

        if (!walletLockGuard.keepsWallet(instruction.user)) return null

        val available = moneyService.findBalance(instruction.user)?.availableAmount ?: return null
        val excess = available.subtract(instruction.thresholdUsd)

        // The daily cap is a rate limit, not a prohibition: filing the whole excess
        // when it exceeds today's allowance is refused every tick forever, so the
        // instruction silently never works. Clamped, the excess drains over days.
        val quote = cryptoWithdrawalService.quote(instruction.user, instruction.network, null)

        // Both ceilings, for one reason: an amount either of them would refuse
        // is refused on every tick forever, and the instruction silently never
        // works. The lifetime allowance differs from the daily one in that it
        // does not come back tomorrow — once it is spent the instruction really
        // does stop until the account verifies, which is correct, but it must
        // stop rather than retry.
        val allowance = listOfNotNull(quote.dailyRemainingUsd, quote.unverifiedRemainingUsd).min()
        val amount = excess.min(allowance)

        if (amount < minThresholdUsd()) return null

        val withdrawal =
            cryptoWithdrawalService.create(
                instruction.user,
                CryptoWithdrawalRequestDto(
                    network = instruction.network,
                    token = instruction.token,
                    toAddress = instruction.toAddress,
                    amount = amount,
                ),
                CryptoWithdrawalOrigin.AUTO_INSTRUCTION,
            )

        eventPublisher.publishEvent(
            AutoWithdrawalFiledEvent(
                userId = instruction.user.id!!,
                amountUsd = amount,
                autoApproved = withdrawal.status == CryptoWithdrawalStatus.APPROVED,
                withdrawalId = withdrawal.id!!,
            ),
        )

        return withdrawal
    }

    /** Ids of every standing instruction currently switched on. */
    @Transactional(readOnly = true)
    fun findAllEnabledIds(): List<Long> = cryptoAutoWithdrawalRepository.findAllEnabledIds()

    /**
     * Files what [id]'s instruction is due, in its own transaction.
     *
     * The scheduler hands ids rather than entities so the row — and its LAZY
     * user association — is loaded inside the transaction that uses it. An
     * instruction deleted between the listing and this call is simply skipped.
     */
    @Transactional
    fun fileFor(id: Long): CryptoWithdrawal? = cryptoAutoWithdrawalRepository.findById(id).orElse(null)?.let { runFor(it) }
}
