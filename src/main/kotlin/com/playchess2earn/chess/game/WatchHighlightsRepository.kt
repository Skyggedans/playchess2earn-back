package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

/** One row of the hub's "Top pools" rail. */
interface WatchPoolRow {
    val gameId: String
    val whiteNickname: String?
    val blackNickname: String?
    val variant: String
    val pool: BigDecimal
    val live: Boolean
}

/** One row of the hub's "Top earners" rail. */
interface WatchEarnerRow {
    val userId: Long
    val nickname: String
    val avatarUrl: String?
    val games: Long
    val wins: Long
    val profit: BigDecimal
}

/**
 * Read-only aggregates behind the Watch hub's side rail.
 *
 * Direct SQL rather than a materialised read model, on the same terms as
 * [com.playchess2earn.chess.puzzle.PuzzleLeaderboardRepository]: the windows are
 * a day at most and a short-TTL cache sits in front. Promote to a `computed_at`
 * read model (the `trophy` pattern) only once it shows up in the slow-query log.
 *
 * Window boundaries arrive as bound `java.util.Date` parameters rather than as
 * `now() - interval` in SQL. The application sets neither a JVM timezone nor
 * `hibernate.jdbc.time_zone`, so `settled_at` holds the instant rendered in the
 * JVM's zone -- and `now()` would render in the database session's zone instead,
 * shifting every window by the offset between them. A bound Date travels the
 * same conversion path the stored value did.
 *
 * Aliases are quoted so Postgres preserves their case for the projections.
 */
interface WatchHighlightsRepository : Repository<Game, String> {
    /**
     * The biggest prize pools worth pointing at: everything running right now,
     * plus everything that settled since [since].
     *
     * The pool is `bet * 2` -- what the winner takes -- which is the number the
     * client already computes and the number the boards advertise.
     * [GameRepository.findTopRunning] deliberately ranks on `bet + commission`
     * instead, because there commission is a priority boost, not prize money.
     */
    @Query(
        value = """
            SELECT g.id                    AS "gameId",
                   g.white_player_nickname AS "whiteNickname",
                   g.black_player_nickname AS "blackNickname",
                   l.variant               AS "variant",
                   l.bet * 2               AS "pool",
                   (g.status IN (:runningStatuses)) AS "live"
            FROM games g
            JOIN lobby l ON l.id = g.id
            WHERE l.bet > 0
              AND (
                    g.status IN (:runningStatuses)
                 OR (g.status IN (:finishedStatuses) AND g.settled_at >= :since)
              )
            ORDER BY "pool" DESC, g.updated_at DESC
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findTopPools(
        @Param("runningStatuses") runningStatuses: List<String>,
        @Param("finishedStatuses") finishedStatuses: List<String>,
        @Param("since") since: Date,
        @Param("limit") limit: Int,
    ): List<WatchPoolRow>

    /**
     * Who is up the most on money games since [since].
     *
     * Built from the settlement facts on the game row -- stake, rake, winner --
     * and not from the ledger: `GAME_RESERVE` and `GAME_RESERVE_RELEASE` are
     * escrow movements, so summing balance transactions counts a stake as a loss
     * the moment it is posted and again when it is returned.
     *
     * A draw contributes zero to both sides rather than being skipped, so it
     * still counts towards the games played and the win rate. `HAVING` keeps the
     * board to players actually up on the day: a rail titled "top earners" that
     * lists a net loss is worse than a shorter rail.
     */
    @Query(
        value = """
            SELECT u.id          AS "userId",
                   u.nickname    AS "nickname",
                   u.avatar_url  AS "avatarUrl",
                   count(*)      AS "games",
                   count(*) FILTER (WHERE p.won) AS "wins",
                   sum(p.delta)  AS "profit"
            FROM (
                SELECT l.white_player_id AS user_id,
                       g.winner_side = 'WHITE' AS won,
                       CASE
                           WHEN g.winner_side = 'WHITE'
                               THEN g.stake_amount - coalesce(g.rake_amount, 0)
                           WHEN g.winner_side IS NULL THEN 0
                           ELSE -g.stake_amount
                       END AS delta
                FROM games g
                JOIN lobby l ON l.id = g.id
                WHERE g.settled IS TRUE
                  AND g.stake_amount > 0
                  AND g.status IN (:finishedStatuses)
                  AND g.settled_at >= :since
                  AND l.white_player_id IS NOT NULL
                UNION ALL
                SELECT l.black_player_id,
                       g.winner_side = 'BLACK',
                       CASE
                           WHEN g.winner_side = 'BLACK'
                               THEN g.stake_amount - coalesce(g.rake_amount, 0)
                           WHEN g.winner_side IS NULL THEN 0
                           ELSE -g.stake_amount
                       END
                FROM games g
                JOIN lobby l ON l.id = g.id
                WHERE g.settled IS TRUE
                  AND g.stake_amount > 0
                  AND g.status IN (:finishedStatuses)
                  AND g.settled_at >= :since
                  AND l.black_player_id IS NOT NULL
            ) p
            JOIN users u ON u.id = p.user_id
            GROUP BY u.id, u.nickname, u.avatar_url
            HAVING sum(p.delta) > 0
            ORDER BY "profit" DESC, "games" DESC
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findTopEarners(
        @Param("finishedStatuses") finishedStatuses: List<String>,
        @Param("since") since: Date,
        @Param("limit") limit: Int,
    ): List<WatchEarnerRow>
}
