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
    val whiteIsBot: Boolean
    val blackIsBot: Boolean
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
                   (g.status IN (:runningStatuses)) AS "live",
                   EXISTS (SELECT 1 FROM user_roles ur WHERE ur.user_id = l.white_player_id AND ur.roles = 'BOT') AS "whiteIsBot",
                   EXISTS (SELECT 1 FROM user_roles ur WHERE ur.user_id = l.black_player_id AND ur.roles = 'BOT') AS "blackIsBot"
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
     * Who is up the most on money games since [since] — counted in rounds
     * (EG-490): every round of a staked series is a game played and money won
     * or lost.
     *
     * The money is the shared rule in `RoundSeatSql`, not a sum over the
     * ledger: `GAME_RESERVE` and `GAME_RESERVE_RELEASE` are escrow movements, so
     * summing balance transactions counts a stake as a loss the moment it is
     * posted and again when it is returned. Where the game was escrowed the rule
     * reads exactly the GAME_WIN and GAME_LOSS it moved; where it was not —
     * every game while `money.enforce` is off — what the round was played for,
     * gated on the stake and deliberately NOT on `settled`, which is false for
     * every such round. Gating on it would zero this rail -- and every other
     * money aggregate -- on every deployment that has not yet turned
     * enforcement on.
     *
     * A draw contributes zero to both sides rather than being skipped, so it
     * still counts towards the games played and the win rate. `HAVING` keeps the
     * board to players actually up on the day: a rail titled "top earners" that
     * lists a net loss is worse than a shorter rail.
     */
    @Query(
        value = """
            WITH $ROUND_MONEY_SINCE
            SELECT u.id          AS "userId",
                   u.nickname    AS "nickname",
                   u.avatar_url  AS "avatarUrl",
                   count(*)      AS "games",
                   count(*) FILTER (WHERE m.result = 'W') AS "wins",
                   sum(m.delta)  AS "profit"
              FROM money m
              JOIN users u ON u.id = m.user_id
             WHERE m.bet > 0
               AND m.played_at >= :since
             GROUP BY u.id, u.nickname, u.avatar_url
            HAVING sum(m.delta) > 0
             ORDER BY "profit" DESC, "games" DESC
             LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findTopEarners(
        @Param("statuses") finishedStatuses: List<String>,
        @Param("since") since: Date,
        @Param("limit") limit: Int,
    ): List<WatchEarnerRow>

    /**
     * What each of [userIds] made in the window `[from, to)`.
     *
     * The bounded twin of [findTopEarners], for a period-over-period delta. No
     * `HAVING` and no `LIMIT`: last week's figure is allowed to be zero or
     * negative, and that is precisely the comparison the arrow is drawing.
     */
    @Query(
        value = """
            WITH players AS (
                SELECT u.id AS user_id FROM users u WHERE u.id IN (:userIds)
            ),
            $ROUND_MONEY_OF_PLAYERS
            SELECT u.id          AS "userId",
                   u.nickname    AS "nickname",
                   u.avatar_url  AS "avatarUrl",
                   count(*)      AS "games",
                   count(*) FILTER (WHERE m.result = 'W') AS "wins",
                   sum(m.delta)  AS "profit"
              FROM money m
              JOIN users u ON u.id = m.user_id
             WHERE m.bet > 0
               AND m.played_at >= :from
               AND m.played_at < :to
             GROUP BY u.id, u.nickname, u.avatar_url
        """,
        nativeQuery = true,
    )
    fun findEarningsBetween(
        @Param("statuses") finishedStatuses: List<String>,
        @Param("from") from: Date,
        @Param("to") to: Date,
        @Param("userIds") userIds: Collection<Long>,
    ): List<WatchEarnerRow>
}
