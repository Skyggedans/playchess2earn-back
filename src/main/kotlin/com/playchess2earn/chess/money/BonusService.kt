package com.playchess2earn.chess.money

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant

/**
 * The bonus balance (EG-815): money a player has been given but may not
 * withdraw until they have staked a multiple of it.
 *
 * A grant is held in [BonusGrant] and touches no balance row. Staked rounds
 * that settle are counted against the player's active grants, oldest first,
 * and a grant whose wagering is met is credited to available through
 * [MoneyService.credit] as a [BalanceTxType.PROMO_BONUS] row — the only moment
 * a bonus moves money. A grant asking for no wagering converts the moment it
 * is made; one still held at its expiry is voided by [expireDue] and moves
 * nothing at all.
 *
 * Only stakes the ledger actually moved count: the listener feeding
 * [recordWager] reads `money.enforce`, so a deployment that settles nothing
 * works nothing off either.
 */
@Service
class BonusService(
    private val grantRepository: BonusGrantRepository,
    private val wagerRepository: BonusWagerRepository,
    private val moneyService: MoneyService,
    private val userRepository: UserRepository,
    private val clock: Clock,
) {
    /**
     * Holds [amount] for [user] until they have staked [wageringMultiplier]
     * times it, and returns the grant.
     *
     * Idempotent on ([referenceType], [referenceId]): asking again for the
     * same prize hands back the grant already made and moves nothing. One
     * still unconverted at [expiresAt] is voided; null never expires.
     */
    @Transactional
    fun grant(
        user: User,
        amount: BigDecimal,
        wageringMultiplier: Int,
        referenceType: String,
        referenceId: String,
        expiresAt: Instant? = null,
    ): BonusGrant {
        if (amount <= BigDecimal.ZERO) throw ApiException(HttpStatus.BAD_REQUEST, "A bonus must be positive")
        if (amount.stripTrailingZeros().scale() > CENT_SCALE) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Amounts are in whole cents")
        }
        if (wageringMultiplier < 0) throw ApiException(HttpStatus.BAD_REQUEST, "Wagering cannot be negative")

        grantRepository.findByReferenceTypeAndReferenceId(referenceType, referenceId)?.let { return it }

        val saved =
            grantRepository.saveAndFlush(
                BonusGrant(
                    userId = user.id!!,
                    amount = amount,
                    wageringRequired = amount.multiply(BigDecimal(wageringMultiplier)),
                    referenceType = referenceType,
                    referenceId = referenceId,
                    expiresAt = expiresAt,
                ),
            )

        if (saved.wageringRequired.signum() > 0) return saved

        return convert(saved)
    }

    /**
     * Counts a settled stake of [amount] toward [userId]'s active grants,
     * once per [reference].
     *
     * The stake goes to the oldest grant first and what is left of it to the
     * next, so a player holding two bonuses finishes one before starting the
     * other. Every grant it reaches is locked first and read after, oldest
     * first — the one order every writer takes them in.
     */
    @Transactional
    fun recordWager(
        userId: Long,
        amount: BigDecimal,
        reference: String,
    ) {
        if (amount <= BigDecimal.ZERO) return
        if (!grantRepository.existsByUserIdAndStatus(userId, BonusGrantStatus.ACTIVE)) return
        if (wagerRepository.insertIfAbsent(userId, reference, amount) == 0) return

        var left = amount

        grantRepository
            .findAllByUserIdAndStatusOrderByCreatedAtAscIdAsc(userId, BonusGrantStatus.ACTIVE)
            .forEach { candidate ->
                if (left.signum() <= 0) return

                val grant = grantRepository.findByIdForUpdate(candidate.id!!) ?: return@forEach

                if (grant.status != BonusGrantStatus.ACTIVE) return@forEach

                // Past its expiry and not swept yet: void it here rather than
                // let a late stake convert it.
                if (grant.isExpiredAt(clock.instant())) {
                    val _ = expire(grant)

                    return@forEach
                }

                val counted = left.min(grant.wageringLeft)
                left = left.subtract(counted)

                val updated = grantRepository.saveAndFlush(grant.copy(wagered = grant.wagered.add(counted)))

                if (updated.wageringLeft.signum() == 0) {
                    val _ = convert(updated)
                }
            }
    }

    /**
     * Voids every held grant whose expiry has passed, and returns how many.
     * Each is locked and re-read first, so a stake converting it at the same
     * moment wins or loses cleanly — never both.
     */
    @Transactional
    fun expireDue(): Int {
        val now = clock.instant()

        return grantRepository
            .findAllByStatusAndExpiresAtLessThanEqualOrderByCreatedAtAscIdAsc(BonusGrantStatus.ACTIVE, now)
            .count { candidate ->
                val grant = grantRepository.findByIdForUpdate(candidate.id!!)

                if (grant == null || grant.status != BonusGrantStatus.ACTIVE || !grant.isExpiredAt(now)) return@count false

                val _ = expire(grant)

                true
            }
    }

    /** Every grant the player holds or held, newest first. */
    @Transactional(readOnly = true)
    fun grantsOf(userId: Long): List<BonusGrant> = grantRepository.findAllByUserIdOrderByCreatedAtDescIdDesc(userId)

    private fun expire(grant: BonusGrant): BonusGrant {
        log.info("Bonus grant {} of {} expired unconverted for user {}", grant.id, grant.amount.toPlainString(), grant.userId)

        return grantRepository.saveAndFlush(grant.copy(status = BonusGrantStatus.EXPIRED))
    }

    private fun convert(grant: BonusGrant): BonusGrant {
        moneyService.credit(
            user = userRepository.getReferenceById(grant.userId),
            amount = grant.amount,
            type = BalanceTxType.PROMO_BONUS,
            referenceType = REF_BONUS_GRANT,
            referenceId = grant.id!!.toString(),
        )

        log.info("Bonus grant {} of {} converted for user {}", grant.id, grant.amount.toPlainString(), grant.userId)

        return grantRepository.saveAndFlush(
            grant.copy(
                wagered = grant.wageringRequired,
                status = BonusGrantStatus.CONVERTED,
                convertedAt = clock.instant(),
            ),
        )
    }

    companion object {
        /** The ledger reference of a converted bonus: `BonusGrant`/<grant id>. */
        const val REF_BONUS_GRANT = "BonusGrant"

        private const val CENT_SCALE = 2

        private val log = LoggerFactory.getLogger(BonusService::class.java)
    }
}
