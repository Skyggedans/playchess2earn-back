package com.playchess2earn.chess.responsible

import org.mockito.Mockito.mock
import java.util.Date

/**
 * In-memory stand-ins for the three repositories.
 *
 * Written out rather than stubbed with `given(...)` because these services read
 * back what they just wrote — `request` reads the limits row twice around a
 * save — and a stub that answers the same thing every time would let a broken
 * write pass. Each delegates the JpaRepository surface it never touches to a
 * mock, so only the queries that matter are spelled out.
 */
class FakeResponsibleLimitsRepository :
    ResponsibleLimitsRepository by mock(ResponsibleLimitsRepository::class.java) {
    private val rows = mutableMapOf<Long, ResponsibleLimits>()
    private var nextId = 1L

    var saveCount = 0
        private set

    override fun findByUserId(userId: Long): ResponsibleLimits? =
        rows.values.firstOrNull { it.userId == userId }

    override fun <S : ResponsibleLimits> save(entity: S): S {
        saveCount++

        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeResponsibleLimitChangeRepository :
    ResponsibleLimitChangeRepository by mock(ResponsibleLimitChangeRepository::class.java) {
    private val rows = mutableMapOf<Long, ResponsibleLimitChange>()
    private var nextId = 1L

    fun all(): List<ResponsibleLimitChange> = rows.values.sortedBy { it.id }

    override fun findPendingByUserId(userId: Long): List<ResponsibleLimitChange> =
        rows.values.filter { it.userId == userId && it.isPending }

    override fun findFirstByUserIdAndFieldAndAppliedAtIsNullAndCancelledAtIsNull(
        userId: Long,
        field: ResponsibleLimitField,
    ): ResponsibleLimitChange? =
        rows.values.firstOrNull { it.userId == userId && it.field == field && it.isPending }

    override fun findDueIds(now: Date): List<Long> =
        rows.values.filter { it.isDue(now) }.mapNotNull { it.id }

    override fun findById(id: Long): java.util.Optional<ResponsibleLimitChange> =
        java.util.Optional.ofNullable(rows[id])

    override fun <S : ResponsibleLimitChange> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

class FakeResponsibleBreakRepository :
    ResponsibleBreakRepository by mock(ResponsibleBreakRepository::class.java) {
    private val rows = mutableMapOf<Long, ResponsibleBreak>()
    private var nextId = 1L

    fun all(): List<ResponsibleBreak> = rows.values.sortedBy { it.id }

    override fun findAllByUserIdOrderByStartedAtDesc(userId: Long): List<ResponsibleBreak> =
        rows.values.filter { it.userId == userId }.sortedByDescending { it.startedAt }

    override fun findEndedTimeoutIds(now: Date): List<Long> =
        rows.values
            .filter {
                it.kind == com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind.TIMEOUT &&
                    it.endedNotifiedAt == null &&
                    it.endsAt != null &&
                    !it.endsAt!!.after(now)
            }
            .mapNotNull { it.id }

    override fun findById(id: Long): java.util.Optional<ResponsibleBreak> =
        java.util.Optional.ofNullable(rows[id])

    override fun <S : ResponsibleBreak> save(entity: S): S {
        @Suppress("UNCHECKED_CAST")
        val stored = (entity.id?.let { entity } ?: entity.withId(nextId++)) as S

        rows[stored.id!!] = stored

        return stored
    }
}

private fun ResponsibleLimits.withId(id: Long): ResponsibleLimits = ResponsibleLimits(
    id = id,
    userId = userId,
    depositDailyUsd = depositDailyUsd,
    depositWeeklyUsd = depositWeeklyUsd,
    depositMonthlyUsd = depositMonthlyUsd,
    stakePerGameUsd = stakePerGameUsd,
    lossDailyUsd = lossDailyUsd,
    lossWeeklyUsd = lossWeeklyUsd,
    depositDailySetAt = depositDailySetAt,
    depositWeeklySetAt = depositWeeklySetAt,
    depositMonthlySetAt = depositMonthlySetAt,
    stakePerGameSetAt = stakePerGameSetAt,
    lossDailySetAt = lossDailySetAt,
    lossWeeklySetAt = lossWeeklySetAt,
    realityCheckMinutes = realityCheckMinutes,
)

private fun ResponsibleLimitChange.withId(id: Long): ResponsibleLimitChange = ResponsibleLimitChange(
    id = id,
    userId = userId,
    field = field,
    fromUsd = fromUsd,
    toUsd = toUsd,
    requestedAt = requestedAt,
    effectiveAt = effectiveAt,
    appliedAt = appliedAt,
    cancelledAt = cancelledAt,
)

private fun ResponsibleBreak.withId(id: Long): ResponsibleBreak = ResponsibleBreak(
    id = id,
    userId = userId,
    kind = kind,
    startedAt = startedAt,
    endsAt = endsAt,
    reopenRequestedAt = reopenRequestedAt,
    reopenEffectiveAt = reopenEffectiveAt,
    payoutState = payoutState,
    payoutWithdrawalId = payoutWithdrawalId,
    payoutAmountUsd = payoutAmountUsd,
    endedNotifiedAt = endedNotifiedAt,
)
