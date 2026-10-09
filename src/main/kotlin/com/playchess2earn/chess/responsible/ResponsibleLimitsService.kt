package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.event.ResponsibleLimitRaiseAppliedEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/** A limit as it stands right now, with whatever is queued behind it. */
data class EffectiveLimit(
    val field: ResponsibleLimitField,
    /** Null = No limit. */
    val capUsd: BigDecimal?,
    val setAt: Date?,
    /** A raise still inside its 24 hours. Null once it lands or is called off. */
    val pending: ResponsibleLimitChange?,
)

/**
 * Reads and writes the six limits, and owns the 24-hour rule.
 *
 * **Lowering applies at once; raising waits.** A limit set with a cool head
 * should not be undone in a heated minute — so the row only ever moves DOWN
 * synchronously, and a raise lives on a change row until its time comes.
 *
 * The raise is **computed on read**, never swept: `effectiveCap` returns the
 * queued target as soon as its hour has passed, whether or not anything has got
 * round to writing it onto the row. That is `AccountLock.isInForce`'s doctrine —
 * no window in which a run-out term still applies, and no write on a read path.
 * Materialising is tidying, done on the next write or by the notice schedule.
 */
@Service
class ResponsibleLimitsService(
    private val responsibleLimitsRepository: ResponsibleLimitsRepository,
    private val responsibleLimitChangeRepository: ResponsibleLimitChangeRepository,
    private val responsibleProperties: ResponsibleProperties,
    private val eventPublisher: ApplicationEventPublisher,
) {
    /** The row, created with every cap at "No limit" the first time it is asked for. */
    @Transactional
    fun limitsFor(userId: Long): ResponsibleLimits =
        responsibleLimitsRepository.findByUserId(userId)
            ?: responsibleLimitsRepository.save(ResponsibleLimits(userId = userId))

    fun pendingFor(userId: Long): List<ResponsibleLimitChange> =
        responsibleLimitChangeRepository.findPendingByUserId(userId)

    /**
     * Every field as it stands, folding in any raise whose 24 hours have run
     * out. One row read plus at most six change rows — the price of never
     * writing on a read.
     */
    fun effectiveLimits(userId: Long, now: Instant = Instant.now()): List<EffectiveLimit> {
        val limits = limitsFor(userId)
        val pending = pendingFor(userId)

        return ResponsibleLimitField.entries.map { effectiveLimit(limits, pending, it, now) }
    }

    fun effectiveLimit(
        limits: ResponsibleLimits,
        pending: List<ResponsibleLimitChange>,
        field: ResponsibleLimitField,
        now: Instant,
    ): EffectiveLimit {
        val queued = pending.firstOrNull { it.field == field }
        val at = Date.from(now)

        return if (queued != null && queued.isDue(at)) {
            EffectiveLimit(field, queued.toUsd, queued.effectiveAt, pending = null)
        } else {
            EffectiveLimit(field, limits.capOf(field), limits.setAtOf(field), queued)
        }
    }

    /**
     * Asks for [capUsd] on [field]. Lowering lands now; raising is queued for 24
     * hours and replaces anything already queued for that field.
     *
     * Returns the change that was written, or null when the value asked for is
     * the one already in force.
     */
    @IgnorableReturnValue
    @Transactional
    fun request(userId: Long, field: ResponsibleLimitField, capUsd: BigDecimal?): ResponsibleLimitChange? {
        requireOnLadder(field, capUsd)

        val now = Instant.now()
        val at = Date.from(now)

        // Tidying before the write: a due raise already counts on read, and
        // this path announces nothing.
        val _ = materializeDue(userId, now)

        val limits = limitsFor(userId)
        val current = effectiveLimit(limits, pendingFor(userId), field, now)

        if (sameCap(current.capUsd, capUsd)) return null

        // A queued raise is dropped either way: replaced by a fresh one, or
        // called off by a lowering. Leaving it standing would let a raise the
        // player has since thought better of land on top of their new floor.
        // Whether there was one to drop makes no difference here.
        val _ = cancelPending(userId, field, at)

        if (isRaise(current.capUsd, capUsd)) {
            // A fresh 24 hours, deliberately. Keeping the earlier clock would
            // let 500 -> 600 (23 hours ago) -> 2500 land within the hour.
            return responsibleLimitChangeRepository.save(
                ResponsibleLimitChange(
                    userId = userId,
                    field = field,
                    fromUsd = current.capUsd,
                    toUsd = capUsd,
                    requestedAt = at,
                    effectiveAt = Date.from(now.plus(responsibleProperties.raiseDelayHours, ChronoUnit.HOURS)),
                ),
            )
        }

        responsibleLimitsRepository.save(limits.withCap(field, capUsd, at))

        return responsibleLimitChangeRepository.save(
            ResponsibleLimitChange(
                userId = userId,
                field = field,
                fromUsd = current.capUsd,
                toUsd = capUsd,
                requestedAt = at,
                effectiveAt = at,
                appliedAt = at,
            ),
        )
    }

    /**
     * Calls off a queued raise. The stored cap never moved, which is exactly
     * why the queued value lives on the change row rather than as a flag on the
     * limits row. The row stays, as history.
     */
    @Transactional
    fun cancelPending(userId: Long, field: ResponsibleLimitField, at: Date = Date()): Boolean {
        val queued = responsibleLimitChangeRepository
            .findFirstByUserIdAndFieldAndAppliedAtIsNullAndCancelledAtIsNull(userId, field)
            ?: return false

        responsibleLimitChangeRepository.save(queued.copy(cancelledAt = at))

        return true
    }

    @Transactional
    fun setRealityCheckMinutes(userId: Long, minutes: Int?) {
        if (minutes != null && minutes !in responsibleProperties.realityCheckMinutes) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Unsupported reality check interval")
        }

        responsibleLimitsRepository.save(limitsFor(userId).copy(realityCheckMinutes = minutes))
    }

    /**
     * Writes every raise whose hour has come onto the limits row.
     *
     * Tidying, not enforcement: `effectiveLimit` already answers with the new
     * cap. Returns what it applied so the caller can announce it.
     */
    @Transactional
    fun materializeDue(userId: Long, now: Instant = Instant.now()): List<ResponsibleLimitChange> {
        val at = Date.from(now)
        val due = pendingFor(userId).filter { it.isDue(at) }

        if (due.isEmpty()) return emptyList()

        var limits = limitsFor(userId)

        due.forEach { limits = limits.withCap(it.field, it.toUsd, it.effectiveAt) }

        responsibleLimitsRepository.save(limits)

        return due.map { responsibleLimitChangeRepository.save(it.copy(appliedAt = at)) }
    }

    /**
     * Applies one due raise by id — the schedule's per-row transaction — and
     * tells the player in the same one (EG-547). The notice's listener is a
     * module listener, which hears nothing published outside a transaction:
     * published after this one, it waited for the resubmission job. Inside,
     * the raise and its notice commit together.
     */
    @IgnorableReturnValue
    @Transactional
    fun materialize(changeId: Long, now: Instant = Instant.now()): ResponsibleLimitChange? {
        val at = Date.from(now)
        val change = responsibleLimitChangeRepository.findById(changeId).orElse(null) ?: return null

        if (!change.isDue(at)) return null

        responsibleLimitsRepository.save(
            limitsFor(change.userId).withCap(change.field, change.toUsd, change.effectiveAt),
        )

        val applied = responsibleLimitChangeRepository.save(change.copy(appliedAt = at))

        eventPublisher.publishEvent(
            ResponsibleLimitRaiseAppliedEvent(
                userId = applied.userId,
                field = applied.field.name,
                toUsd = applied.toUsd,
                changeId = applied.id,
            ),
        )

        return applied
    }

    private fun requireOnLadder(field: ResponsibleLimitField, capUsd: BigDecimal?) {
        val allowed = responsibleProperties.ladderFor(field)

        if (allowed.none { sameCap(it, capUsd) }) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That is not one of the limits on offer")
        }
    }

    private companion object {
        /** By value, so 500 and 500.00 are the same cap. */
        fun sameCap(a: BigDecimal?, b: BigDecimal?): Boolean = when {
            a == null || b == null -> a == null && b == null
            else -> a.compareTo(b) == 0
        }
    }
}
