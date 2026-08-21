package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.util.Date

/**
 * A player's standing responsible-gaming limits. One row per user, created
 * lazily with defaults on first read — the `UserSettingsService.settingsFor`
 * pattern.
 *
 * **A null cap means "No limit", not "unset".** The alternative — a sentinel
 * like `-1` or a very large number — leaks into the wire, into every sum and
 * into every comparison; null keeps the whole thing to one helper
 * ([isRaise]). Every cap starts null, so the feature is opt-in: shipping it
 * with the design's example values would silently cap every existing account
 * the day it deploys.
 *
 * Each cap carries its own `*SetAt`, because the screen prints "set by you on
 * Jun 2" per field and a row-level `updatedAt` cannot answer that.
 *
 * [realityCheckMinutes] lives here rather than in `user_settings` because that
 * row is REPLACED wholesale on every settings autosave; a compliance control
 * must not be losable that way. It also keeps the screen to one payload, so the
 * timeout banner and the reminder segment can never come from two requests that
 * disagree.
 */
@Entity
@Table(
    name = "responsible_limits",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_responsible_limits_user", columnNames = ["user_id"]),
    ],
)
class ResponsibleLimits(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "user_id", nullable = false)
    val userId: Long,

    @Column(name = "deposit_daily_usd", precision = 18, scale = 2)
    val depositDailyUsd: BigDecimal? = null,

    @Column(name = "deposit_weekly_usd", precision = 18, scale = 2)
    val depositWeeklyUsd: BigDecimal? = null,

    @Column(name = "deposit_monthly_usd", precision = 18, scale = 2)
    val depositMonthlyUsd: BigDecimal? = null,

    @Column(name = "stake_per_game_usd", precision = 18, scale = 2)
    val stakePerGameUsd: BigDecimal? = null,

    @Column(name = "loss_daily_usd", precision = 18, scale = 2)
    val lossDailyUsd: BigDecimal? = null,

    @Column(name = "loss_weekly_usd", precision = 18, scale = 2)
    val lossWeeklyUsd: BigDecimal? = null,

    @Column(name = "deposit_daily_set_at")
    val depositDailySetAt: Date? = null,

    @Column(name = "deposit_weekly_set_at")
    val depositWeeklySetAt: Date? = null,

    @Column(name = "deposit_monthly_set_at")
    val depositMonthlySetAt: Date? = null,

    @Column(name = "stake_per_game_set_at")
    val stakePerGameSetAt: Date? = null,

    @Column(name = "loss_daily_set_at")
    val lossDailySetAt: Date? = null,

    @Column(name = "loss_weekly_set_at")
    val lossWeeklySetAt: Date? = null,

    /** Null = Off. Otherwise the reminder interval, in minutes. */
    @Column(name = "reality_check_minutes")
    val realityCheckMinutes: Int? = null,
) : AbstractEntity() {
    fun capOf(field: ResponsibleLimitField): BigDecimal? = when (field) {
        ResponsibleLimitField.DEPOSIT_DAILY -> depositDailyUsd
        ResponsibleLimitField.DEPOSIT_WEEKLY -> depositWeeklyUsd
        ResponsibleLimitField.DEPOSIT_MONTHLY -> depositMonthlyUsd
        ResponsibleLimitField.STAKE_PER_GAME -> stakePerGameUsd
        ResponsibleLimitField.LOSS_DAILY -> lossDailyUsd
        ResponsibleLimitField.LOSS_WEEKLY -> lossWeeklyUsd
    }

    fun setAtOf(field: ResponsibleLimitField): Date? = when (field) {
        ResponsibleLimitField.DEPOSIT_DAILY -> depositDailySetAt
        ResponsibleLimitField.DEPOSIT_WEEKLY -> depositWeeklySetAt
        ResponsibleLimitField.DEPOSIT_MONTHLY -> depositMonthlySetAt
        ResponsibleLimitField.STAKE_PER_GAME -> stakePerGameSetAt
        ResponsibleLimitField.LOSS_DAILY -> lossDailySetAt
        ResponsibleLimitField.LOSS_WEEKLY -> lossWeeklySetAt
    }
}

/**
 * True when moving from [from] to [to] LOOSENS the limit — the direction that
 * has to wait 24 hours.
 *
 * Null is the maximum, so `null -> anything` tightens and `anything -> null`
 * loosens. A first-ever setting therefore tightens and applies at once, which
 * is what anyone picking their first limit expects.
 */
fun isRaise(from: BigDecimal?, to: BigDecimal?): Boolean = when {
    from == null -> false
    to == null -> true
    else -> to > from
}

fun ResponsibleLimits.withCap(
    field: ResponsibleLimitField,
    capUsd: BigDecimal?,
    setAt: Date,
): ResponsibleLimits = copy(
    depositDailyUsd = if (field == ResponsibleLimitField.DEPOSIT_DAILY) capUsd else depositDailyUsd,
    depositWeeklyUsd = if (field == ResponsibleLimitField.DEPOSIT_WEEKLY) capUsd else depositWeeklyUsd,
    depositMonthlyUsd = if (field == ResponsibleLimitField.DEPOSIT_MONTHLY) capUsd else depositMonthlyUsd,
    stakePerGameUsd = if (field == ResponsibleLimitField.STAKE_PER_GAME) capUsd else stakePerGameUsd,
    lossDailyUsd = if (field == ResponsibleLimitField.LOSS_DAILY) capUsd else lossDailyUsd,
    lossWeeklyUsd = if (field == ResponsibleLimitField.LOSS_WEEKLY) capUsd else lossWeeklyUsd,
    depositDailySetAt = if (field == ResponsibleLimitField.DEPOSIT_DAILY) setAt else depositDailySetAt,
    depositWeeklySetAt = if (field == ResponsibleLimitField.DEPOSIT_WEEKLY) setAt else depositWeeklySetAt,
    depositMonthlySetAt = if (field == ResponsibleLimitField.DEPOSIT_MONTHLY) setAt else depositMonthlySetAt,
    stakePerGameSetAt = if (field == ResponsibleLimitField.STAKE_PER_GAME) setAt else stakePerGameSetAt,
    lossDailySetAt = if (field == ResponsibleLimitField.LOSS_DAILY) setAt else lossDailySetAt,
    lossWeeklySetAt = if (field == ResponsibleLimitField.LOSS_WEEKLY) setAt else lossWeeklySetAt,
)

fun ResponsibleLimits.copy(
    depositDailyUsd: BigDecimal? = this.depositDailyUsd,
    depositWeeklyUsd: BigDecimal? = this.depositWeeklyUsd,
    depositMonthlyUsd: BigDecimal? = this.depositMonthlyUsd,
    stakePerGameUsd: BigDecimal? = this.stakePerGameUsd,
    lossDailyUsd: BigDecimal? = this.lossDailyUsd,
    lossWeeklyUsd: BigDecimal? = this.lossWeeklyUsd,
    depositDailySetAt: Date? = this.depositDailySetAt,
    depositWeeklySetAt: Date? = this.depositWeeklySetAt,
    depositMonthlySetAt: Date? = this.depositMonthlySetAt,
    stakePerGameSetAt: Date? = this.stakePerGameSetAt,
    lossDailySetAt: Date? = this.lossDailySetAt,
    lossWeeklySetAt: Date? = this.lossWeeklySetAt,
    realityCheckMinutes: Int? = this.realityCheckMinutes,
): ResponsibleLimits = ResponsibleLimits(
    id = this.id,
    userId = this.userId,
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
).apply {
    this.createdAt = this@copy.createdAt
    this.updatedAt = this@copy.updatedAt
}
