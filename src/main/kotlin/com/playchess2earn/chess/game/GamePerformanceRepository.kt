package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

/**
 * One finished game, seen from one player's side of it.
 *
 * [won] is null for a draw, which is what makes a draw countable in the games
 * played without being counted as either result.
 */
interface PerformanceGameRow {
    val playedAt: Date
    val won: Boolean?

    /** What the game moved for this player: 0 for a casual game. */
    val delta: BigDecimal
    val ratingDelta: Int?
}

/**
 * The per-game rows a performance panel aggregates.
 *
 * A `Repository` rather than a `JpaRepository`: this reads games from a seat's
 * point of view and has no business saving one.
 */
interface GamePerformanceRepository : Repository<Game, String> {
    /**
     * Every finished game [userId] played in `[from, to)`, newest last.
     *
     * The money arm reuses `WatchHighlightsRepository.findTopEarners`' CASE
     * verbatim -- winner takes the stake less the rake, loser gives up the
     * stake, a draw moves nothing -- because that expression is what
     * `MoneyService.settle` actually posts. Summing balance transactions instead
     * would count a stake as a loss when the escrow is reserved and again when
     * it is released.
     *
     * Casual games still come back, with a zero delta. They are games the player
     * played; they are not money that moved, and the caller counts the two
     * populations separately.
     *
     * Only the stake gates the money arm -- `settled` does not, for the reason
     * spelled out on `WatchHighlightsRepository.findTopEarners`: it records
     * whether the ledger moved, and it is false for every game while
     * `money.enforce` is off.
     *
     * The window is measured on `coalesce(settled_at, updated_at, created_at)`,
     * the same expression the filter uses, so a casual game -- which never gets
     * a `settled_at` -- cannot fall out of a window it belongs to.
     */
    @Query(
        value = """
            SELECT p.played_at    AS "playedAt",
                   p.won          AS "won",
                   p.delta        AS "delta",
                   p.rating_delta AS "ratingDelta"
            FROM (
                SELECT coalesce(g.settled_at, g.updated_at, g.created_at) AS played_at,
                       g.winner_side = 'WHITE' AS won,
                       CASE
                           WHEN coalesce(g.stake_amount, 0) <= 0 THEN 0
                           WHEN g.winner_side = 'WHITE'
                               THEN g.stake_amount - coalesce(g.rake_amount, 0)
                           WHEN g.winner_side IS NULL THEN 0
                           ELSE -g.stake_amount
                       END AS delta,
                       g.white_rating_delta AS rating_delta
                FROM games g
                JOIN lobby l ON l.id = g.id
                WHERE l.white_player_id = :userId
                  AND g.status IN (:finishedStatuses)
                  AND coalesce(g.settled_at, g.updated_at, g.created_at) >= :from
                  AND coalesce(g.settled_at, g.updated_at, g.created_at) < :to
                UNION ALL
                SELECT coalesce(g.settled_at, g.updated_at, g.created_at),
                       g.winner_side = 'BLACK',
                       CASE
                           WHEN coalesce(g.stake_amount, 0) <= 0 THEN 0
                           WHEN g.winner_side = 'BLACK'
                               THEN g.stake_amount - coalesce(g.rake_amount, 0)
                           WHEN g.winner_side IS NULL THEN 0
                           ELSE -g.stake_amount
                       END,
                       g.black_rating_delta
                FROM games g
                JOIN lobby l ON l.id = g.id
                WHERE l.black_player_id = :userId
                  AND g.status IN (:finishedStatuses)
                  AND coalesce(g.settled_at, g.updated_at, g.created_at) >= :from
                  AND coalesce(g.settled_at, g.updated_at, g.created_at) < :to
            ) p
            ORDER BY p.played_at
        """,
        nativeQuery = true,
    )
    fun findUserGamesBetween(
        @Param("userId") userId: Long,
        @Param("finishedStatuses") finishedStatuses: List<String>,
        @Param("from") from: Date,
        @Param("to") to: Date,
    ): List<PerformanceGameRow>
}
