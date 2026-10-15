package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalQuoteDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto
import com.playchess2earn.chess.crypto.dto.toDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStandingPort
import com.playchess2earn.chess.user.User
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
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
 * `reject` refunds the hold, and so does the owner's `cancel`. Every transition is
 * status-guarded so a re-run cannot double-move funds, and every decision on a
 * filed request — an approve, a reject, the clock's release, a cancel — checks
 * that status on the row as read under its lock, so two at once cannot both apply
 * (EG-581). The actual on-chain send and settlement happen later in
 * [CryptoWithdrawalProcessor].
 *
 * A person past the no-verification allowance may file the request to wait for
 * the identity check instead (EG-587): reserved as AWAITING_KYC, one per
 * account, and released by create's own rules once the check is approved —
 * [releaseAwaitingKyc], run by the approval's listener and by the hold sweep.
 *
 * Stablecoins are 1:1, so the requested token [CryptoWithdrawalRequestDto.amount]
 * is also its USD value. The amount is what leaves the balance; a flat fee comes
 * out of it, and the chain carries the remainder.
 */
@Service
class CryptoWithdrawalService(
    private val cryptoProperties: CryptoProperties,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val moneyService: MoneyService,
    private val payoutHoldPort: PayoutHoldPort,
    private val autoWithdrawalPauseService: AutoWithdrawalPauseService,
    private val kycStandingPort: KycStandingPort,
    private val kycProperties: KycProperties,
    private val confirmationService: CryptoWithdrawalConfirmationService,
) {
    /**
     * [origin] says who filed this. It stamps the resulting row — a later
     * [reject] uses it to decide whether to pause the standing instruction that
     * filed the request — and it is what any rule that only applies to a person
     * at a keyboard is allowed to branch on. It defaults to [CryptoWithdrawalOrigin.USER]
     * because the wallet controller is the only caller that can be a person.
     *
     * With [CryptoWithdrawalRequestDto.awaitVerification], a request whose one
     * refusal is the no-verification allowance is reserved and saved as
     * AWAITING_KYC instead of refused (EG-587). Nothing is decided for it yet:
     * no hold is looked at and nothing approves itself until the check has
     * passed, and then [releaseAwaitingKyc] decides by the same [route]. One
     * may wait per account; a second is a 409 `WITHDRAWAL_AWAITING_KYC`.
     */
    @Transactional
    fun create(
        user: User,
        dto: CryptoWithdrawalRequestDto,
        origin: CryptoWithdrawalOrigin = CryptoWithdrawalOrigin.USER,
    ): CryptoWithdrawal {
        val config = cryptoProperties.withdrawal

        // Disabled withdrawals are the state of the service, not of the request.
        if (!config.enabled) throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, WITHDRAWALS_DISABLED)

        val refusal = refusalReason(user, dto.network, dto.amount, origin)

        // The allowance is the last refusal checked, so when it is the one
        // reported, it is the only one there is. Only a person may wait: no
        // scheduler passes an identity check.
        val awaitsVerification =
            dto.awaitVerification && origin.isHuman && refusal?.code == ApiErrorCode.KYC_ALLOWANCE_EXCEEDED

        if (refusal != null && !awaitsVerification) throw refusal.toException()

        // Before the code, so a second waiting request never costs one.
        if (awaitsVerification) requireNoneAwaitingKyc(user)

        // After the cheap refusals, so that being under the minimum or over a
        // limit never costs somebody their code — and only for a request a
        // person filed, because no scheduler reads an inbox.
        if (cryptoProperties.withdrawal.confirmation.enabled && origin.isHuman) {
            confirmationService.verifyAndConsume(user, dto, dto.confirmationCode)
        }

        val amountUsd = dto.amount

        // The fee comes out of the amount: the balance loses exactly what was
        // asked for, and the chain carries the remainder. The minimum enforced
        // above is what keeps that remainder positive.
        val netAmount = amountUsd.subtract(config.feeUsd)

        moneyService.reserveForWithdrawal(user, amountUsd)

        val routing = if (awaitsVerification) Routing.AWAITING_KYC else route(user.id!!, amountUsd, dto.network, Date())

        val filed =
            CryptoWithdrawal(
                user = user,
                network = dto.network,
                token = dto.token,
                toAddress = dto.toAddress,
                amount = dto.amount,
                amountUsd = amountUsd,
                feeUsd = config.feeUsd,
                totalChargeUsd = amountUsd,
                netAmount = netAmount,
                feeMode = CryptoWithdrawalFeeMode.DEDUCTED,
                status = routing.status,
                holdReason = routing.holdReason,
                autoApproveAfter = routing.autoApproveAfter,
                filedByAutoWithdrawal = origin != CryptoWithdrawalOrigin.USER,
                approvedAt = routing.approvedAt,
                queuedAt = routing.queuedAt,
                reviewStartedAt = routing.reviewStartedAt,
            )

        return if (awaitsVerification) saveAwaitingKyc(filed) else cryptoWithdrawalRepository.save(filed)
    }

    /**
     * Where a request goes once it is filed: held, approved at once, or queued
     * for an admin. Create's rules, and the very ones an approved identity
     * check releases a waiting request by, so the two cannot drift apart.
     *
     * A hold does not reject the request or touch the reserve — it only
     * withholds the automatic approval, so the payout waits for a human
     * while a fair-play question about the account is open. Nor does anything
     * approve itself while withdrawals or its network are switched off: create
     * has refused it by then, but a request released from the wait may meet
     * either, and nothing would send it. It waits for an admin instead.
     */
    private fun route(
        userId: Long,
        amountUsd: BigDecimal,
        network: CryptoNetwork,
        now: Date,
    ): Routing {
        val config = cryptoProperties.withdrawal
        val hold = payoutHoldPort.hold(userId)

        val autoApprove =
            hold == null &&
                config.enabled &&
                cryptoProperties.network(network).enabled &&
                amountUsd < config.autoApproveThresholdUsd &&
                amountUsd < config.manualApprovalCeilingUsd

        return Routing(
            status = if (autoApprove) CryptoWithdrawalStatus.APPROVED else CryptoWithdrawalStatus.REQUESTED,
            holdReason = hold?.reason,
            // Only a hold that carries a term gets a clock. Everything else
            // waits for a human, which is what a null here means.
            autoApproveAfter = hold?.delay?.let { Date(now.time + it.toMillis()) },
            // An auto-approved request never waited in the queue, and a
            // queued one has not been approved. A hold with no term is a
            // person's to look at, and that is when the look begins.
            approvedAt = if (autoApprove) now else null,
            queuedAt = if (autoApprove) null else now,
            reviewStartedAt = if (hold != null && hold.delay == null) now else null,
        )
    }

    /** What [route] decided: the status a request enters and the facts that go with it. */
    private data class Routing(
        val status: CryptoWithdrawalStatus,
        val holdReason: String? = null,
        val autoApproveAfter: Date? = null,
        val approvedAt: Date? = null,
        val queuedAt: Date? = null,
        val reviewStartedAt: Date? = null,
    ) {
        companion object {
            /** Waiting for the identity check: nothing decided, so nothing stamped. */
            val AWAITING_KYC = Routing(status = CryptoWithdrawalStatus.AWAITING_KYC)
        }
    }

    /**
     * Refuses with the 409 `WITHDRAWAL_AWAITING_KYC` when [user] already has a
     * request waiting for the identity check — the check [create] makes, and the
     * one the code endpoint makes before it e-mails a code for a request that
     * [create] would refuse (EG-593).
     */
    fun requireNoneAwaitingKyc(user: User) {
        if (cryptoWithdrawalRepository.findAllByUserIdAndStatus(user.id!!, CryptoWithdrawalStatus.AWAITING_KYC).isNotEmpty()) {
            throw alreadyAwaitingKyc()
        }
    }

    /**
     * Writes a request that waits for the identity check, flushed, so the
     * partial unique index `uq_crypto_withdrawals_awaiting_kyc` answers inside
     * this call rather than at commit. Two filed at once both read "none
     * waiting" before either committed; the second insert waits on the first
     * and is refused. It gets the same 409 as the check in [create], and its
     * rollback takes its reserve with it.
     */
    private fun saveAwaitingKyc(row: CryptoWithdrawal): CryptoWithdrawal =
        try {
            cryptoWithdrawalRepository.saveAndFlush(row)
        } catch (e: DataIntegrityViolationException) {
            if (!e.violates(AWAITING_KYC_INDEX)) throw e

            throw alreadyAwaitingKyc()
        }

    private fun alreadyAwaitingKyc() =
        CodedApiException(
            HttpStatus.CONFLICT,
            ApiErrorCode.WITHDRAWAL_AWAITING_KYC,
            "A withdrawal is already waiting for your identity check",
        )

    /**
     * Releases [userId]'s request waiting for the identity check, once there
     * is nothing left for it to wait for: the account is verified, or the
     * allowance is no longer enforced. Returns how many went (EG-587).
     *
     * Each is read again under its row lock and released only while it is
     * still AWAITING_KYC. An approval delivered twice, the listener and the
     * sweep at once, or the owner's cancel in between then cannot release one
     * twice or bring a cancelled one back. The verification is asked again
     * rather than taken from the event, so a stale message releases nothing.
     *
     * Released by [route], create's rules applied now rather than when it was
     * filed: held, approved at once, or queued from this moment, so a request
     * that waited for its check does not jump the queue. Stamped
     * [CryptoWithdrawal.kycReleasedAt], which is what "Continue withdrawal"
     * opens. The money stays where create reserved it.
     */
    @Transactional
    fun releaseAwaitingKyc(userId: Long): Int =
        cryptoWithdrawalRepository
            .findAllByUserIdAndStatus(userId, CryptoWithdrawalStatus.AWAITING_KYC)
            .mapNotNull { it.id }
            .count { releaseAwaitingKycRow(it) }

    private fun releaseAwaitingKycRow(id: Long): Boolean {
        val withdrawal = cryptoWithdrawalRepository.findByIdForUpdate(id) ?: return false

        if (withdrawal.status != CryptoWithdrawalStatus.AWAITING_KYC) return false

        val userId = withdrawal.user.id!!

        if (!hasNothingToWaitFor(userId)) return false

        val now = Date()
        val routing = route(userId, withdrawal.amountUsd, withdrawal.network, now)

        cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = routing.status,
                holdReason = routing.holdReason,
                autoApproveAfter = routing.autoApproveAfter,
                approvedAt = routing.approvedAt,
                queuedAt = routing.queuedAt,
                reviewStartedAt = routing.reviewStartedAt,
                kycReleasedAt = now,
            ),
        )

        return true
    }

    /**
     * The accounts with a request still waiting for the identity check that
     * has nothing left to wait for, for the hold sweep to release (EG-587).
     *
     * The approval's listener is the release's first chance, and it misses a
     * request filed while the approval was committing: the listener looked
     * before that request was there, and the event does not come again. With
     * the allowance switched off there is nothing to wait for at all.
     */
    @Transactional(readOnly = true)
    fun releasableAwaitingKycUserIds(): List<Long> =
        cryptoWithdrawalRepository
            .findAllByStatus(CryptoWithdrawalStatus.AWAITING_KYC)
            .map { it.user.id!! }
            .distinct()
            .filter { hasNothingToWaitFor(it) }

    /** Whether a request of [userId] waiting for the identity check may go: verified, or no check required. */
    private fun hasNothingToWaitFor(userId: Long): Boolean =
        !kycProperties.allowance.enforce || kycStandingPort.standingFor(userId).isVerified

    /**
     * Requests whose timed hold has run out. Read-only; the release re-reads each
     * one under its row lock, inside its own transaction.
     */
    fun expiredHoldIds(): List<Long> =
        cryptoWithdrawalRepository
            .findAllByStatusAndAutoApproveAfterLessThanEqual(CryptoWithdrawalStatus.REQUESTED, Date())
            .mapNotNull { it.id }

    /**
     * Approves one request whose delayed hold has expired, if nothing new stands
     * in its way. Returns false when there was nothing to do.
     *
     * `approvedBy = null` on purpose: nobody approved this. The clock did, and the
     * audit trail should say so rather than name an administrator who never looked
     * at it.
     *
     * The hold is re-checked, and any hold at all stops the release — including a
     * fresh fair-play review opened while the request waited. A clock running out
     * is permission to look again, not permission to pay.
     */
    @Transactional
    fun releaseExpiredHold(id: Long): Boolean {
        val withdrawal = loadForUpdate(id)

        if (withdrawal.status != CryptoWithdrawalStatus.REQUESTED) return false

        val deadline = withdrawal.autoApproveAfter ?: return false

        if (deadline.after(Date())) return false

        val hold = payoutHoldPort.hold(withdrawal.user.id!!)

        // A hold with no term is a human's to lift. A hold with a term is this
        // one, already served.
        if (hold != null && hold.delay == null) {
            cryptoWithdrawalRepository.save(
                withdrawal.copy(
                    holdReason = hold.reason,
                    autoApproveAfter = null,
                    reviewStartedAt = withdrawal.reviewStartedAt ?: Date(),
                ),
            )

            return false
        }

        cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.APPROVED,
                holdReason = null,
                autoApproveAfter = null,
                approvedAt = Date(),
            ),
        )

        return true
    }

    // The refusal below throws after it has written the hold and the start of
    // the review, and those writes must outlive the 409. Every other
    // ApiException in here is thrown before anything is written.
    @Transactional(noRollbackFor = [ApiException::class])
    fun approve(
        id: Long,
        adminId: Long,
    ): CryptoWithdrawal {
        val withdrawal = loadForUpdate(id)

        if (withdrawal.status != CryptoWithdrawalStatus.REQUESTED) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Withdrawal is not awaiting approval")
        }

        // Re-check the invariant: a queued request must not breach a limit that
        // later requests already consumed. It is already counted, so add 0.
        enforceDailyLimit(withdrawal.user, BigDecimal.ZERO)

        // And re-check the hold. A request can sit here for days, and a fair-play
        // review may have opened after it was filed — approving on the strength
        // of a stale row is exactly how the money leaves during a review. The
        // hold lifts by itself when the case resolves, either way.
        val hold = payoutHoldPort.hold(withdrawal.user.id!!)

        // A hold whose term has already passed is spent: it says "hold for 48
        // hours", and the request has waited them. Treating it as live here would
        // mean an admin could not approve a payout the sweeper is about to release
        // by itself.
        val standing = hold?.takeUnless { it.delay != null && withdrawal.autoApproveAfter?.after(Date()) == false }

        if (standing != null) {
            // Only a hold with no term is a review; a live term is a wait.
            cryptoWithdrawalRepository.save(
                withdrawal.copy(
                    holdReason = standing.reason,
                    reviewStartedAt = if (standing.delay == null) withdrawal.reviewStartedAt ?: Date() else withdrawal.reviewStartedAt,
                ),
            )

            throw ApiException(HttpStatus.CONFLICT, standing.reason)
        }

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.APPROVED,
                approvedBy = adminId,
                holdReason = null,
                approvedAt = Date(),
            ),
        )
    }

    @Transactional
    fun reject(
        id: Long,
        adminId: Long,
        reason: String,
    ): CryptoWithdrawal {
        val withdrawal = loadForUpdate(id)

        // A request waiting for the identity check may be turned down too: the
        // check may never come, and its money is reserved meanwhile.
        if (withdrawal.status !in REJECTABLE_STATUSES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Withdrawal cannot be rejected")
        }

        moneyService.releaseWithdrawal(withdrawal.user, withdrawal.totalChargeUsd)

        val rejected =
            cryptoWithdrawalRepository.save(
                withdrawal.copy(
                    status = CryptoWithdrawalStatus.REJECTED,
                    rejectionReason = reason,
                    approvedBy = adminId,
                ),
            )

        // The reserve this request held is the scheduler's only idempotency
        // key; giving it back with nobody in the loop means the same excess
        // re-files against the same destination every following tick unless
        // the instruction that filed it is switched off here.
        autoWithdrawalPauseService.pauseIfAutoFiled(rejected, failed = false)

        return rejected
    }

    /**
     * The owner calls back a request nobody has approved or sent: free and at
     * once, the money straight back to available and the request CANCELLED
     * (EG-585).
     *
     * Read under the row lock, like every other way out of REQUESTED, and before
     * the balance is touched. Of a cancel and an approve at once, the second
     * waits for the first and sees what it committed: an approve that came first
     * leaves nothing to cancel, a cancel that came first leaves nothing to
     * approve, and a second cancel finds the first one's CANCELLED.
     *
     * Somebody else's request is not found rather than forbidden, so an id says
     * nothing about whose it is. No ledger row, as with a reject: the reserve was
     * a hold, not a settled move. And no pause of an instruction: a request one
     * filed is never [cancellable][CryptoWithdrawal.isCancellable], so it never
     * gets this far.
     */
    @Transactional
    fun cancel(
        user: User,
        id: Long,
    ): CryptoWithdrawal {
        val withdrawal = loadForUpdate(id)

        if (withdrawal.user.id != user.id) throw ApiException(HttpStatus.NOT_FOUND, "Withdrawal $id not found")

        if (!withdrawal.isCancellable) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.WITHDRAWAL_NOT_CANCELLABLE,
                "This withdrawal can no longer be cancelled",
            )
        }

        moneyService.releaseWithdrawal(user, withdrawal.totalChargeUsd)

        return cryptoWithdrawalRepository.save(
            withdrawal.copy(
                status = CryptoWithdrawalStatus.CANCELLED,
                cancelledAt = Date(),
            ),
        )
    }

    /** The wire form of [row]. */
    fun view(row: CryptoWithdrawal): CryptoWithdrawalDto = views(listOf(row)).single()

    /** The wire form of [rows]: what a row cannot know of itself, the configuration, is added here. */
    fun views(rows: List<CryptoWithdrawal>): List<CryptoWithdrawalDto> {
        val reviewEtaHours = cryptoProperties.withdrawal.reviewEtaHours

        return rows.map { it.toDto(reviewEtaHours = reviewEtaHours, queuePosition = queuePosition(it)) }
    }

    /**
     * A request's place in the payout queue: 1 plus the requests of every user
     * that wait for a person and joined the queue before it. Null for a
     * request that is not waiting for a person: held (by a review or by a
     * clock), approved, waiting for verification or settled.
     *
     * A held request is outside the queue, so it neither has a place nor
     * pushes anybody back. The place is a count over the other requests, so
     * it moves up as the ones ahead are decided. One count per waiting row;
     * the settled rows of a history cost nothing.
     *
     * A request with no queue time, filed by a replica that predates it while
     * a deploy rolls out, joined the queue when it was filed.
     */
    private fun queuePosition(row: CryptoWithdrawal): Int? {
        val queuedAt = row.queuedAt ?: row.createdAt
        val id = row.id

        if (row.status != CryptoWithdrawalStatus.REQUESTED || row.holdReason != null || row.autoApproveAfter != null) return null
        if (queuedAt == null || id == null) return null

        return 1 + cryptoWithdrawalRepository.countQueuedAhead(queuedAt, id).toInt()
    }

    fun history(user: User): List<CryptoWithdrawal> = cryptoWithdrawalRepository.findAllByUserIdOrderByCreatedAtDesc(user.id!!)

    /** The withdrawals in [status], the longest in the queue first, so the place the owner is told is the place in this list. */
    fun pending(status: CryptoWithdrawalStatus): List<CryptoWithdrawal> =
        cryptoWithdrawalRepository.findAllByStatusInQueueOrder(status)

    /**
     * How much of this user's held balance is on its way out, and across how
     * many requests.
     *
     * A pending balance is two different things wearing one number — a stake
     * escrowed in a live game and a withdrawal already filed — and the wallet
     * says so. This is the withdrawal half; the rest of pending is escrow.
     */
    fun pendingHold(user: User): CryptoPendingHold =
        CryptoPendingHold(
            usd = cryptoWithdrawalRepository.sumTotalChargeByUserAndStatusIn(user.id!!, CryptoWithdrawalStatus.PENDING_STATUSES),
            count = cryptoWithdrawalRepository.countByUserIdAndStatusIn(user.id!!, CryptoWithdrawalStatus.PENDING_STATUSES).toInt(),
        )

    /**
     * What a withdrawal would cost this user right now, for the form to draw.
     *
     * Every refusal it reports is a refusal [create] enforces, because both read
     * the same [refusalReason]. Funds are the one deliberate exception: the
     * ledger is the authority on those and checks them at submission, so the
     * balance here is advisory and never a gate.
     */
    @Transactional(readOnly = true)
    fun quote(
        user: User,
        network: CryptoNetwork,
        amountUsd: BigDecimal?,
    ): CryptoWithdrawalQuoteDto {
        val config = cryptoProperties.withdrawal
        val available = moneyService.findBalance(user)?.availableAmount ?: BigDecimal.ZERO
        // One boundary for the used amount and the reset, read once: a quote
        // asked across midnight must not count from one day and reset at another.
        val windowStart = dailyWindowStart()
        val remaining = config.dailyLimitUsd.subtract(usedSince(user, windowStart)).max(BigDecimal.ZERO)
        val refusal = amountUsd?.let { refusalReason(user, network, it, windowStart = windowStart) }
        val standing = kycStandingPort.standingFor(user.id!!)
        val allowanceRemaining = unverifiedRemainingUsd(user, CryptoWithdrawalOrigin.USER)

        return CryptoWithdrawalQuoteDto(
            network = network,
            withdrawalsEnabled = config.enabled,
            feeUsd = config.feeUsd,
            minAmountUsd = minAmountUsd(config),
            dailyLimitUsd = config.dailyLimitUsd,
            dailyRemainingUsd = remaining,
            availableUsd = available,
            // Clamped by the allowance too: a "max" control that fills in an
            // amount the server then refuses is worse than no control at all.
            maxAmountUsd = listOfNotNull(available, remaining, allowanceRemaining).min(),
            amountUsd = amountUsd,
            netAmountUsd = amountUsd?.subtract(config.feeUsd),
            valid = refusal == null,
            rejectionReason = refusal?.message,
            rejectionCode = refusal?.code?.name,
            verified = standing.isVerified,
            verificationStatus = standing.status,
            verificationRequired = refusal?.code == ApiErrorCode.KYC_ALLOWANCE_EXCEEDED,
            unverifiedAllowanceUsd = allowanceRemaining?.let { kycProperties.allowance.lifetimeUsd },
            unverifiedUsedUsd = allowanceRemaining?.let { lifetimeWithdrawnUsd(user) },
            unverifiedRemainingUsd = allowanceRemaining,
            dailyResetsAt = windowStart.plus(1, ChronoUnit.DAYS).toEpochMilli(),
        )
    }

    /**
     * Why this request would be refused, or null. [create] throws it and the
     * quote reports it, so the form can never offer something the server will
     * turn down. Funds are not checked here — see [quote].
     *
     * [Refusal.code] is set only where a client has to BRANCH on the reason
     * rather than print it. The refusals that predate machine-readable codes
     * keep none: adding one would be a promise that something reads it.
     */
    private fun refusalReason(
        user: User,
        network: CryptoNetwork,
        amountUsd: BigDecimal,
        origin: CryptoWithdrawalOrigin = CryptoWithdrawalOrigin.USER,
        windowStart: Instant = dailyWindowStart(),
    ): Refusal? {
        val config = cryptoProperties.withdrawal
        val minimum = minAmountUsd(config)
        val allowanceRemaining = unverifiedRemainingUsd(user, origin)

        return when {
            !config.enabled -> Refusal(message = WITHDRAWALS_DISABLED)
            !cryptoProperties.network(network).enabled -> Refusal(message = "Network $network is not enabled")
            amountUsd <= BigDecimal.ZERO -> Refusal(message = "Amount must be positive")
            amountUsd < minimum -> Refusal(message = "Minimum withdrawal is $minimum")
            usedSince(user, windowStart).add(amountUsd) > config.dailyLimitUsd -> Refusal(message = DAILY_LIMIT_EXCEEDED)
            allowanceRemaining != null && amountUsd > allowanceRemaining ->
                Refusal(
                    message =
                        "Verify your identity to withdraw more than " +
                            "$${kycProperties.allowance.lifetimeUsd} in total",
                    code = ApiErrorCode.KYC_ALLOWANCE_EXCEEDED,
                )

            else -> null
        }
    }

    /**
     * How much more may leave without a verified identity behind it, or null
     * when the allowance does not apply to this request at all.
     *
     * Null in three cases, and each is a decision rather than an omission:
     * enforcement is off; the account is verified, so the cap is gone for good;
     * or this is a self-exclusion payout. That last one is the important one —
     * routing it through the cap would pay an unverified player $500 of their
     * $2,000 and trap the rest, against the written promise that a break returns
     * the money rather than holding it. The destination there is never
     * free-form: it is an address the account has already been paid out to, so
     * the allowance was spent proving it. Self-excluding to escape the cap costs
     * the account its ability to play.
     */
    private fun unverifiedRemainingUsd(user: User, origin: CryptoWithdrawalOrigin): BigDecimal? {
        if (!kycProperties.allowance.enforce) return null

        if (origin == CryptoWithdrawalOrigin.SELF_EXCLUSION) return null

        if (kycStandingPort.standingFor(user.id!!).isVerified) return null

        return kycProperties.allowance.lifetimeUsd.subtract(lifetimeWithdrawnUsd(user)).max(BigDecimal.ZERO)
    }

    /**
     * Everything this account has ever taken out, gross.
     *
     * Gross for the reason [usedTodayUsd] is: two caps computed on different
     * bases is a bug nobody notices. Rejected, failed and cancelled withdrawals
     * gave the money back, so they never left without verification and do not
     * count. Nor does a request waiting for the identity check: it leaves only
     * once the check has passed, so what is still allowed without verifying
     * stays withdrawable beside it (EG-587).
     *
     * Read only while an account is unverified. That is only correct because
     * approval cannot be revoked — `uq_kyc_verifications_approved` makes it
     * permanent. If it ever becomes revocable this is wrong, and an account that
     * withdrew $10,000 while verified would be walled forever; it would then
     * need a `filed_while_unverified` column on `crypto_withdrawals` so the sum
     * can exclude what left with a verified identity behind it.
     */
    fun lifetimeWithdrawnUsd(user: User): BigDecimal =
        cryptoWithdrawalRepository.sumAmountUsd(user.id!!, LIFETIME_STATUSES)

    /**
     * A refusal on its way out: the sentence a person reads, and — where a
     * client has to act differently rather than merely say something different
     * — the code it acts on.
     */
    private data class Refusal(
        val message: String,
        val code: ApiErrorCode? = null,
    ) {
        fun toException(status: HttpStatus = HttpStatus.BAD_REQUEST) =
            code?.let { CodedApiException(status, it, message) } ?: ApiException(status, message)
    }

    /**
     * The effective floor: never at or below the fee, whatever the configured
     * minimum says, so no configuration can produce a zero or negative send.
     */
    fun minAmountUsd(config: CryptoProperties.Withdrawal): BigDecimal = config.minAmountUsd.max(config.feeUsd.add(MIN_NET_USD))

    /**
     * What this user has already spent of today's limit. Public so a quote can
     * report the very window enforcement applies, rather than a second copy of
     * it that can drift.
     *
     * The window is UTC-midnight-to-now, while [CryptoProperties.Withdrawal.dailyLimitUsd]
     * describes a rolling 24h. Left as it is deliberately — changing it changes
     * behaviour and belongs in its own change.
     */
    fun usedTodayUsd(user: User): BigDecimal = usedSince(user, dailyWindowStart())

    /**
     * Where today's limit window opens: the last UTC midnight. The one place it
     * is decided, so what the limit counts from and when the quote says it
     * resets (a day later) cannot drift apart.
     */
    private fun dailyWindowStart(): Instant = Instant.now().truncatedTo(ChronoUnit.DAYS)

    private fun usedSince(
        user: User,
        windowStart: Instant,
    ): BigDecimal = cryptoWithdrawalRepository.sumAmountUsdSince(user.id!!, DAILY_LIMIT_STATUSES, Date.from(windowStart))

    /**
     * The limit counts the gross amount — what the user asked for — so the cap
     * cannot be stretched by the size of the fee.
     */
    private fun enforceDailyLimit(
        user: User,
        additionalUsd: BigDecimal,
    ) {
        if (usedTodayUsd(user).add(additionalUsd) > cryptoProperties.withdrawal.dailyLimitUsd) {
            throw ApiException(HttpStatus.BAD_REQUEST, DAILY_LIMIT_EXCEEDED)
        }
    }

    /**
     * The withdrawal a decision is about, under its row lock until the
     * transaction ends (EG-581). The status the decision checks is then the
     * committed one: of two decisions at once, the second waits here and sees
     * what the first did, instead of saving its copy of the row over it.
     */
    private fun loadForUpdate(id: Long): CryptoWithdrawal =
        cryptoWithdrawalRepository.findByIdForUpdate(id)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "Withdrawal $id not found")

    companion object {
        /** The smallest net a signed transaction may carry. */
        private val MIN_NET_USD = BigDecimal("0.01")

        private const val WITHDRAWALS_DISABLED = "Withdrawals are disabled"
        private const val DAILY_LIMIT_EXCEEDED = "Daily withdrawal limit exceeded"

        /** The partial unique index that lets one request per account wait for the identity check (V140). */
        private const val AWAITING_KYC_INDEX = "uq_crypto_withdrawals_awaiting_kyc"

        /**
         * What counts against today's limit: what was filed and has not given
         * its money back. A request waiting for the identity check counts —
         * its money was filed on the day it was filed.
         */
        private val DAILY_LIMIT_STATUSES =
            listOf(
                CryptoWithdrawalStatus.REQUESTED,
                CryptoWithdrawalStatus.APPROVED,
                CryptoWithdrawalStatus.PROCESSING,
                CryptoWithdrawalStatus.COMPLETED,
                CryptoWithdrawalStatus.AWAITING_KYC,
            )

        /**
         * What counts against the no-verification allowance: what has left, or
         * is on its way, without an identity check behind it. The daily list
         * without AWAITING_KYC — see [lifetimeWithdrawnUsd].
         */
        private val LIFETIME_STATUSES =
            listOf(
                CryptoWithdrawalStatus.REQUESTED,
                CryptoWithdrawalStatus.APPROVED,
                CryptoWithdrawalStatus.PROCESSING,
                CryptoWithdrawalStatus.COMPLETED,
            )

        /** What an admin may still turn down: anything not yet sent, or waiting for the check. */
        private val REJECTABLE_STATUSES =
            listOf(
                CryptoWithdrawalStatus.REQUESTED,
                CryptoWithdrawalStatus.APPROVED,
                CryptoWithdrawalStatus.AWAITING_KYC,
            )
    }
}

/**
 * Whether this failure, or one it was caused by, is the database refusing a
 * write by [constraint]. The name is the tell: Hibernate reports it on its
 * [ConstraintViolationException], and Spring's translation keeps it in its
 * message.
 */
private fun Throwable.violates(constraint: String): Boolean =
    generateSequence(this) { it.cause }
        .take(MAX_CAUSE_DEPTH)
        .any {
            (it as? ConstraintViolationException)?.constraintName?.contains(constraint, ignoreCase = true) == true ||
                it.message?.contains(constraint, ignoreCase = true) == true
        }

private const val MAX_CAUSE_DEPTH = 10

/** What [CryptoWithdrawalService.pendingHold] answers: held USD and how many requests hold it. */
data class CryptoPendingHold(
    val usd: BigDecimal,
    val count: Int,
)
