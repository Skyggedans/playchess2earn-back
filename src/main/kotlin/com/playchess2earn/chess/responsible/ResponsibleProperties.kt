package com.playchess2earn.chess.responsible

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal

/**
 * The ladders the settings screen offers, and the switches around them.
 *
 * The ladders are served to the client rather than hardcoded there: the server
 * has to validate against them anyway (nothing stops a client asking for a
 * $1,000,000 daily cap), and one source beats two. They live in config so
 * changing what is on offer is a config change, not a deploy.
 *
 * [enforce] defaults to **true**, unlike `money.enforce` or
 * `puzzle.paid-modes-enabled`. A responsible-gaming feature shipped dark is
 * worse than one not shipped: the screen would promise enforcement that does
 * not happen. It exists only so a limit can be switched off in an incident.
 */
@ConfigurationProperties(prefix = "responsible")
data class ResponsibleProperties(
    val enforce: Boolean = true,

    /** How long a raise waits before it takes effect. */
    val raiseDelayHours: Long = 24,

    /** How long after a reopening is asked for it takes effect. */
    val reopenDelayHours: Long = 24,

    /** How far back a reality-check pulse may be asked about. */
    val pulseMaxWindowHours: Long = 24,

    /** Reminder intervals the screen offers, in minutes. Off is always offered. */
    val realityCheckMinutes: List<Int> = listOf(30, 60, 120),

    /** Timeout lengths the screen offers, in days. */
    val timeoutDays: List<Int> = listOf(1, 7, 30),

    /** Self-exclusion lengths the screen offers, in months. Permanent is always offered. */
    val selfExclusionMonths: List<Int> = listOf(6, 12),

    val depositDailyUsd: List<BigDecimal?> = ladder("100", "250", "500", "1000", "2500"),
    val depositWeeklyUsd: List<BigDecimal?> = ladder("250", "500", "1500", "2500", "5000"),
    val depositMonthlyUsd: List<BigDecimal?> = ladder("1000", "2500", "4000", "10000"),
    val stakePerGameUsd: List<BigDecimal?> = ladder("5", "10", "25", "50", "100", "250"),
    val lossDailyUsd: List<BigDecimal?> = ladder("25", "50", "100", "250"),
    val lossWeeklyUsd: List<BigDecimal?> = ladder("100", "200", "500", "1000"),
) {
    /** The values offered for [field]. A trailing null is "No limit". */
    fun ladderFor(field: ResponsibleLimitField): List<BigDecimal?> = when (field) {
        ResponsibleLimitField.DEPOSIT_DAILY -> depositDailyUsd
        ResponsibleLimitField.DEPOSIT_WEEKLY -> depositWeeklyUsd
        ResponsibleLimitField.DEPOSIT_MONTHLY -> depositMonthlyUsd
        ResponsibleLimitField.STAKE_PER_GAME -> stakePerGameUsd
        ResponsibleLimitField.LOSS_DAILY -> lossDailyUsd
        ResponsibleLimitField.LOSS_WEEKLY -> lossWeeklyUsd
    }

    private companion object {
        /** Every ladder ends in "No limit", which is what a null entry means. */
        fun ladder(vararg values: String): List<BigDecimal?> =
            values.map { BigDecimal(it) } + listOf(null)
    }
}
