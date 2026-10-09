package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.event.ResponsibleBreakEndedEvent
import com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * Starts, extends and reads the pauses a player puts on themselves.
 *
 * Nothing here can shorten one. A timeout is extended by writing ANOTHER row
 * with a later end, never by mutating the standing one, and [activeBreak] takes
 * the one that ends last — which gives extension, "self-exclude while a timeout
 * runs" and a concurrent double-submit their right answers from a single line.
 * The same shape as `AccountLockService.activeLock`.
 */
@Service
class ResponsibleBreakService(
    private val responsibleBreakRepository: ResponsibleBreakRepository,
    private val responsibleProperties: ResponsibleProperties,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(ResponsibleBreakService::class.java)

    /**
     * The pause in force, or null.
     *
     * Expiry is COMPUTED, never swept: no scheduler, no window in which a
     * run-out timeout still blocks, and no write on a read path. The one ending
     * LAST governs, so a permanent exclusion always wins.
     */
    fun activeBreak(userId: Long, now: Date = Date()): ResponsibleBreak? =
        responsibleBreakRepository
            .findAllByUserIdOrderByStartedAtDesc(userId)
            .filter { it.isInForce(now) }
            .maxByOrNull { it.endsAt?.time ?: Long.MAX_VALUE }

    /**
     * Pauses the money side for [days].
     *
     * Refuses anything that would not outlast what is already standing: a
     * shorter row would simply lose to [activeBreak] and silently do nothing,
     * and answering 400 is more honest than a no-op that reads as success.
     */
    @IgnorableReturnValue
    @Transactional
    fun startTimeout(userId: Long, days: Int): ResponsibleBreak {
        if (days !in responsibleProperties.timeoutDays) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unsupported timeout length")
        }

        val now = Instant.now()
        val endsAt = Date.from(now.plus(days.toLong(), ChronoUnit.DAYS))

        requireLonger(userId, endsAt, Date.from(now))

        return responsibleBreakRepository.save(
            ResponsibleBreak(
                userId = userId,
                kind = ResponsibleBreakKind.TIMEOUT,
                startedAt = Date.from(now),
                endsAt = endsAt,
            ),
        )
    }

    /**
     * Closes the money side for [months], or for good when [months] is null.
     *
     * Publishes [SelfExclusionStartedEvent] so `crypto` can return the balance.
     * An event rather than a call, so this module never learns what a network
     * or a token is.
     */
    @IgnorableReturnValue
    @Transactional
    fun startSelfExclusion(userId: Long, months: Int?): ResponsibleBreak {
        if (months != null && months !in responsibleProperties.selfExclusionMonths) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unsupported self-exclusion length")
        }

        val now = Instant.now()
        val startedAt = Date.from(now)
        val endsAt = months?.let {
            Date.from(now.atZone(ZoneOffset.UTC).plusMonths(it.toLong()).toInstant())
        }

        requireLonger(userId, endsAt, startedAt)

        val saved = responsibleBreakRepository.save(
            ResponsibleBreak(
                userId = userId,
                kind = ResponsibleBreakKind.SELF_EXCLUSION,
                startedAt = startedAt,
                endsAt = endsAt,
                payoutState = ResponsibleBreakPayoutState.PENDING,
            ),
        )

        eventPublisher.publishEvent(
            SelfExclusionStartedEvent(userId = userId, breakId = saved.id!!, permanent = months == null),
        )

        return saved
    }

    /**
     * Asks to reopen the account.
     *
     * Only a dated self-exclusion can be reopened, only from 30 days before its
     * end, and only with a further 24 hours' wait on top — never earlier than
     * the term the player chose. A permanent exclusion has no way back.
     */
    @IgnorableReturnValue
    @Transactional
    fun requestReopen(userId: Long): ResponsibleBreak {
        val now = Instant.now()
        val at = Date.from(now)
        val standing = activeBreak(userId, at)
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "There is nothing to reopen")

        if (standing.kind != ResponsibleBreakKind.SELF_EXCLUSION) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A timeout ends on its own")
        }

        val endsAt = standing.endsAt
            ?: throw ApiException(HttpStatus.BAD_REQUEST, "A permanent self-exclusion is final")

        val reopenableFrom = standing.reopenableFrom()

        if (reopenableFrom != null && at.before(reopenableFrom)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Reopening cannot be asked for yet")
        }

        if (standing.reopenRequestedAt != null) return standing

        val wait = Date.from(now.plus(responsibleProperties.reopenDelayHours, ChronoUnit.HOURS))

        return responsibleBreakRepository.save(
            standing.copy(
                reopenRequestedAt = at,
                reopenEffectiveAt = if (wait.after(endsAt)) wait else endsAt,
            ),
        )
    }

    /** Records what `crypto` did with the balance. Idempotent: events re-publish. */
    @Transactional
    fun settlePayout(
        breakId: Long,
        state: ResponsibleBreakPayoutState,
        withdrawalId: Long?,
        amountUsd: BigDecimal?,
    ) {
        val standing = responsibleBreakRepository.findById(breakId).orElse(null) ?: return

        // The first settlement stands (EG-510). The crypto side can run twice
        // for one exclusion -- resubmitted after a replica stopped before
        // Modulith marked its run complete -- and the second run finds the
        // money already reserved and the day's cap spent: its BELOW_MINIMUM
        // would write over the withdrawal the first one filed.
        if (standing.payoutState != ResponsibleBreakPayoutState.PENDING) {
            log.warn("Payout of break {} is already {}; {} left unrecorded", breakId, standing.payoutState, state)

            return
        }

        responsibleBreakRepository.save(
            standing.copy(
                payoutState = state,
                payoutWithdrawalId = withdrawalId,
                payoutAmountUsd = amountUsd,
            ),
        )
    }

    /**
     * Marks an ended timeout announced, once, and tells the player in the
     * same transaction (EG-547): the notice's listener is a module listener,
     * which hears nothing published outside one.
     */
    @IgnorableReturnValue
    @Transactional
    fun markEndedNotified(breakId: Long): ResponsibleBreak? {
        val standing = responsibleBreakRepository.findById(breakId).orElse(null) ?: return null

        if (standing.endedNotifiedAt != null) return null

        val marked = responsibleBreakRepository.save(standing.copy(endedNotifiedAt = Date()))

        eventPublisher.publishEvent(ResponsibleBreakEndedEvent(userId = marked.userId, breakId = marked.id))

        return marked
    }

    fun endedTimeoutIds(now: Date = Date()): List<Long> =
        responsibleBreakRepository.findEndedTimeoutIds(now)

    private companion object {
        /** Below this, an "extension" is just the clock having moved. */
        const val MEANINGFUL_EXTENSION_MS = 60L * 60 * 1000
    }

    private fun requireLonger(userId: Long, endsAt: Date?, now: Date) {
        val standing = activeBreak(userId, now) ?: return

        if (standing.kind == ResponsibleBreakKind.SELF_EXCLUSION && standing.endsAt == null) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A permanent self-exclusion is final")
        }

        val standingEnd = standing.endsAt?.time ?: Long.MAX_VALUE
        val proposedEnd = endsAt?.time ?: Long.MAX_VALUE

        // By a meaningful margin, not by arithmetic. Picking "24 hours" again
        // during a 24-hour timeout lands a minute or so past the standing end
        // simply because time has passed since it started — which is longer,
        // technically, and a no-op in every way that matters. Answering 400
        // says so; silently writing another row and adding ninety seconds is
        // the one outcome that helps nobody. Every offered option is a whole
        // number of days, so a real extension clears this by a mile.
        if (proposedEnd - standingEnd < MEANINGFUL_EXTENSION_MS) {
            throw ApiException(HttpStatus.BAD_REQUEST, "A break can be made longer, never shorter")
        }
    }
}
