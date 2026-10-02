package com.playchess2earn.chess.player

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.math.BigDecimal
import java.util.Date

/**
 * One player's precomputed catalog aggregates — a read model, not a fact.
 *
 * It exists so the board can ORDER BY total winnings, win rate and games played.
 * Those live in the rounds (EG-490), which the paginated query over `users` has never
 * seen, so before this table the aggregates could only be fetched for the rows a
 * page had already selected: enough to render a page, never enough to order the
 * board.
 *
 * Everything here is derived and disposable. [PlayerStatsWriteRepository]
 * recomputes a player from scratch on every conclusion of one of their rounds and
 * [PlayerStatsProjectionService.recomputeAll] rebuilds the whole table nightly,
 * so a lost event costs freshness and never correctness. [computedAt] is what
 * makes that staleness visible.
 *
 * No association to `User` in either direction: `player` may read `user`, but an
 * inverse `User.stats` would close a module cycle, and there is no foreign key
 * for the same reason a cache has none.
 */
@Entity
@Table(name = "player_stats")
data class PlayerStats(
    @Id
    @Column(name = "user_id")
    val userId: Long = 0,
    @Column(nullable = false)
    val games: Int = 0,
    @Column(nullable = false)
    val wins: Int = 0,
    @Column(nullable = false)
    val draws: Int = 0,
    @Column(nullable = false)
    val losses: Int = 0,
    @Column(name = "win_pct", nullable = false)
    val winPct: Int = 0,
    /**
     * Net over the player's staked finished rounds, by the money rule in
     * `RoundSeatSql`: the stake less the rake when they won, the stake when
     * they lost, nothing on a draw — as the ledger moved it, or as the round
     * was played for where nothing was escrowed. Can be negative.
     */
    // Precision and length are spelled out because `ddl-auto=update` runs after
    // Flyway and rewrites any column whose mapping disagrees with the migration:
    // without these it widened total_won to numeric(38,2) and last_form to
    // varchar(255) behind V114's back.
    @Column(name = "total_won", nullable = false, precision = 19, scale = 2)
    val totalWon: BigDecimal = BigDecimal.ZERO,
    /** Mean stake over their staked games; null when they have never staked. */
    @Column(name = "avg_stake", precision = 19, scale = 2)
    val avgStake: BigDecimal? = null,
    @Column(name = "last_game_at")
    val lastGameAt: Date? = null,
    /** Rating change from the most recent rated game, 0 when there is none. */
    @Column(name = "last_trend", nullable = false)
    val lastTrend: Int = 0,
    /** Last up-to-5 results, oldest→newest, as "W"/"D"/"L" characters; an annulled round has none. */
    @Column(name = "last_form", nullable = false, length = 5)
    val lastForm: String = "",
    @Column(name = "computed_at", nullable = false)
    val computedAt: Date = Date(0),
)

/** Reads the catalog aggregates for a page of players. */
interface PlayerStatsReadRepository : JpaRepository<PlayerStats, Long> {
    fun findByUserIdIn(userIds: Collection<Long>): List<PlayerStats>
}
