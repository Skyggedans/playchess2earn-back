package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.responsible.dto.ResponsibleBreakCreateDto
import com.playchess2earn.chess.responsible.dto.ResponsibleBreakDto
import com.playchess2earn.chess.responsible.dto.ResponsibleLimitDto
import com.playchess2earn.chess.responsible.dto.ResponsibleLimitUpdateDto
import com.playchess2earn.chess.responsible.dto.ResponsiblePendingRaiseDto
import com.playchess2earn.chess.responsible.dto.ResponsibleSessionPulseDto
import com.playchess2earn.chess.responsible.dto.ResponsibleStatusDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import com.playchess2earn.chess.shared.reputation.ReputationGuard
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * What the responsible-play screen talks to. Composes the limits, break and
 * usage services into the one payload the screen reads and the handful of
 * writes it makes.
 */
@Service
class ResponsibleService(
    private val responsibleLimitsService: ResponsibleLimitsService,
    private val responsibleBreakService: ResponsibleBreakService,
    private val responsibleUsageService: ResponsibleUsageService,
    private val responsibleProperties: ResponsibleProperties,
    private val moneyProperties: MoneyProperties,
    private val reputationGuard: ReputationGuard,
) {
    @Transactional
    fun status(userId: Long): ResponsibleStatusDto {
        val now = Instant.now()
        val limits = responsibleLimitsService.limitsFor(userId)
        val pending = responsibleLimitsService.pendingFor(userId)

        return ResponsibleStatusDto(
            limits = ResponsibleLimitField.entries.map { field ->
                responsibleLimitsService
                    .effectiveLimit(limits, pending, field, now)
                    .toDto(responsibleUsageService.usedUsd(userId, field, now), now, responsibleProperties)
            },
            realityCheckMinutes = limits.realityCheckMinutes,
            realityCheckOptions = responsibleProperties.realityCheckMinutes,
            timeoutDays = responsibleProperties.timeoutDays,
            selfExclusionMonths = responsibleProperties.selfExclusionMonths,
            activeBreak = responsibleBreakService.activeBreak(userId, Date.from(now))?.toDto(),
            // A loss limit is measured over a ledger `money.enforce` decides
            // whether to write at all. Off, the sum is always zero and the limit
            // can never fire — say so rather than promise an enforcement that
            // is not happening.
            lossLimitsAdvisory = !moneyProperties.enforce,
            platformStakeCapUsd = reputationGuard.stakeCapFor(userId),
        )
    }

    @Transactional
    fun updateLimit(userId: Long, dto: ResponsibleLimitUpdateDto): ResponsibleStatusDto {
        responsibleLimitsService.request(userId, dto.field.toLimitField(), dto.capUsd)

        return status(userId)
    }

    @Transactional
    fun cancelPendingRaise(userId: Long, field: String): ResponsibleStatusDto {
        // false when nothing was queued; the screen re-reads the status either way.
        val _ = responsibleLimitsService.cancelPending(userId, field.toLimitField())

        return status(userId)
    }

    @Transactional
    fun setRealityCheck(userId: Long, minutes: Int?): ResponsibleStatusDto {
        responsibleLimitsService.setRealityCheckMinutes(userId, minutes)

        return status(userId)
    }

    @Transactional
    fun startBreak(userId: Long, dto: ResponsibleBreakCreateDto): ResponsibleStatusDto {
        when (dto.kind.toBreakKind()) {
            ResponsibleBreakKind.TIMEOUT -> {
                val days = dto.days
                    ?: throw ApiException(HttpStatus.BAD_REQUEST, "A timeout needs a length")

                responsibleBreakService.startTimeout(userId, days)
            }

            ResponsibleBreakKind.SELF_EXCLUSION ->
                responsibleBreakService.startSelfExclusion(userId, dto.months)
        }

        return status(userId)
    }

    @Transactional
    fun requestReopen(userId: Long): ResponsibleStatusDto {
        responsibleBreakService.requestReopen(userId)

        return status(userId)
    }

    /**
     * The reminder's three numbers, counted from a moment the CLIENT supplies:
     * the app knows when this sitting started, the server has no session.
     *
     * [rawSince] is clamped to the last [ResponsibleProperties.pulseMaxWindowHours]
     * and never to the future. Not for privacy — this reports only the caller's
     * own money, and the wallet already hands them their whole ledger — but to
     * bound the scan on a screen that asks every few seconds, and to stop a
     * buggy client drawing a month's losses as a session figure.
     */
    fun sessionPulse(userId: Long, rawSince: Long): ResponsibleSessionPulseDto {
        val now = Instant.now()
        val floor = now.minus(responsibleProperties.pulseMaxWindowHours, ChronoUnit.HOURS)
        val since = Instant.ofEpochMilli(rawSince).coerceIn(floor, now)
        val at = Date.from(since)

        return ResponsibleSessionPulseDto(
            sinceEpochMs = since.toEpochMilli(),
            moneyGames = responsibleUsageService.moneyGamesSince(userId, at),
            netResultUsd = responsibleUsageService.netResultSince(userId, at),
        )
    }
}

private fun String.toLimitField(): ResponsibleLimitField =
    ResponsibleLimitField.entries.firstOrNull { it.name == this.uppercase() }
        ?: throw ApiException(HttpStatus.BAD_REQUEST, "Unknown limit")

private fun String.toBreakKind(): ResponsibleBreakKind =
    ResponsibleBreakKind.entries.firstOrNull { it.name == this.uppercase() }
        ?: throw ApiException(HttpStatus.BAD_REQUEST, "Unknown break kind")

private fun EffectiveLimit.toDto(
    usedUsd: java.math.BigDecimal?,
    now: Instant,
    properties: ResponsibleProperties,
): ResponsibleLimitDto {
    val period = field.period

    return ResponsibleLimitDto(
        field = field.name,
        capUsd = capUsd,
        usedUsd = usedUsd,
        remainingUsd = if (capUsd == null || usedUsd == null) {
            null
        } else {
            (capUsd - usedUsd).max(java.math.BigDecimal.ZERO)
        },
        resetsAt = period?.let { ResponsibleWindows.end(it, now).toEpochMilli() },
        setAt = setAt?.time,
        pending = pending?.let { ResponsiblePendingRaiseDto(it.toUsd, it.effectiveAt.time) },
        options = properties.ladderFor(field),
    )
}

private fun ResponsibleBreak.toDto(): ResponsibleBreakDto = ResponsibleBreakDto(
    kind = kind.name,
    startedAt = startedAt.time,
    endsAt = endsAt?.time,
    reopenableFrom = reopenableFrom()?.time,
    reopenRequestedAt = reopenRequestedAt?.time,
    reopenEffectiveAt = reopenEffectiveAt?.time,
    payoutState = payoutState?.name,
    payoutAmountUsd = payoutAmountUsd,
    payoutWithdrawalId = payoutWithdrawalId,
)
