package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Date

/**
 * A user's running puzzle totals — the hub's stats block and streak.
 *
 * Maintained incrementally on every solve rather than aggregated on read: the
 * hub is the landing screen of the feature and would otherwise scan the whole
 * attempts table on every visit.
 *
 * [lastFreeOn] gates the free daily puzzle, and [lastSolvedOn] is what makes the
 * streak a *day* streak — both are dates, not timestamps, so the rule is "a
 * calendar day", not "24 hours".
 */
@Entity
@Table(
    name = "puzzle_stats",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_puzzle_stats_user", columnNames = ["user_id"]),
    ],
)
class PuzzleStats(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(name = "solved_count", nullable = false)
    val solvedCount: Int = 0,
    @Column(name = "failed_count", nullable = false)
    val failedCount: Int = 0,
    @Column(name = "day_streak", nullable = false)
    val dayStreak: Int = 0,
    @Column(name = "best_streak", nullable = false)
    val bestStreak: Int = 0,
    @Column(name = "last_solved_on")
    val lastSolvedOn: LocalDate? = null,
    @Column(name = "last_free_on")
    val lastFreeOn: LocalDate? = null,
    @Column(name = "paid_sessions", nullable = false)
    val paidSessions: Int = 0,
    @Column(name = "paid_sessions_won", nullable = false)
    val paidSessionsWon: Int = 0,
    /** Lifetime payouts minus stakes, in USD. */
    @Column(name = "net_earned", nullable = false, precision = 19, scale = 2)
    val netEarned: BigDecimal = BigDecimal.ZERO,
) : AbstractEntity() {
    /** Share of paid sessions that paid out, as a whole percentage. */
    val winRatePercent: Int
        get() = if (paidSessions == 0) 0 else (paidSessionsWon * 100) / paidSessions
}

fun PuzzleStats.copy(
    solvedCount: Int = this.solvedCount,
    failedCount: Int = this.failedCount,
    dayStreak: Int = this.dayStreak,
    bestStreak: Int = this.bestStreak,
    lastSolvedOn: LocalDate? = this.lastSolvedOn,
    lastFreeOn: LocalDate? = this.lastFreeOn,
    paidSessions: Int = this.paidSessions,
    paidSessionsWon: Int = this.paidSessionsWon,
    netEarned: BigDecimal = this.netEarned,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzleStats =
    PuzzleStats(
        id = this.id,
        user = this.user,
        solvedCount = solvedCount,
        failedCount = failedCount,
        dayStreak = dayStreak,
        bestStreak = bestStreak,
        lastSolvedOn = lastSolvedOn,
        lastFreeOn = lastFreeOn,
        paidSessions = paidSessions,
        paidSessionsWon = paidSessionsWon,
        netEarned = netEarned,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
