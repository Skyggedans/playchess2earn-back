package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

/**
 * One finished round, seen from the side its player had in it (EG-490).
 *
 * [won] is null for a draw and for a round a fair-play verdict annulled
 * ([annulled], EG-445), which is what makes them countable in the games played
 * without being counted as either result.
 */
interface PerformanceGameRow {
    val playedAt: Date
    val won: Boolean?
    val annulled: Boolean

    /** What the round moved for this player — `RoundSeatSql` says how that is read. */
    val delta: BigDecimal
    val ratingDelta: Int?
}

/**
 * The per-round rows a performance panel aggregates.
 *
 * A `Repository` rather than a `JpaRepository`: this reads rounds from a seat's
 * point of view and has no business saving one.
 */
interface GamePerformanceRepository : Repository<GameRound, GameRoundId> {
    /**
     * Every finished round [userId] played in `[from, to)`, newest last.
     *
     * The money is the shared rule in `RoundSeatSql` — the same one the
     * catalog's `total_won` and the top-earners rails read, which
     * `PlayerEarningsConsistencyTest` holds them to: what the ledger moved
     * wherever the game was escrowed, and otherwise what the round was played
     * for.
     *
     * Casual rounds still come back, with a zero delta. They are games the
     * player played; they are not money that moved, and the caller counts the
     * two populations separately.
     *
     * The window is measured on when the round ended. `played_at` is cast to a
     * plain timestamp in the session's zone — the JVM's — the conversion
     * `settled_at` was written with, so the projection reads it back as the
     * instant it was.
     */
    @Query(
        value = """
            WITH $ROUND_MONEY_OF_USER
            SELECT cast(m.played_at AS timestamp)                            AS "playedAt",
                   CASE m.result WHEN 'W' THEN true WHEN 'L' THEN false END AS "won",
                   m.annulled                                                AS "annulled",
                   m.delta                                                   AS "delta",
                   m.rating_delta                                            AS "ratingDelta"
              FROM money m
             WHERE m.played_at >= :from
               AND m.played_at < :to
             ORDER BY m.played_at, m.game_id, m.round_number
        """,
        nativeQuery = true,
    )
    fun findUserGamesBetween(
        @Param("userId") userId: Long,
        @Param("statuses") finishedStatuses: List<String>,
        @Param("from") from: Date,
        @Param("to") to: Date,
    ): List<PerformanceGameRow>
}
