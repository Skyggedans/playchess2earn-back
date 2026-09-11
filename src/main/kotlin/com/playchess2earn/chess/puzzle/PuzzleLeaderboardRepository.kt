package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

/**
 * One row of the top-earners board.
 *
 * [title] is the verified title stored on the user and [rating] their headline
 * rating; together they are what `playerTitleLabel` needs to pick the badge, so
 * the row carries both rather than costing a second lookup per player.
 */
interface PuzzleEarnerRow {
    val userId: Long
    val nickname: String
    val avatarUrl: String?
    val title: String?
    val rating: Int
    val solved: Long
    val earned: BigDecimal
}

/** Seated players per mode over a window — the popularity signal. */
interface PuzzleModeSeatsRow {
    val mode: String
    val players: Long
}

/**
 * Read-only aggregates over settled sessions.
 *
 * Money is `payout - stake` per staked seat, and a refund is neutral: a seat
 * whose outcome is `REFUNDED` never played — the table was cancelled and the
 * escrow went back, or nobody solved anything and everyone got their stake as
 * payout — so it is left out of every sum rather than counted as a loss of the
 * stake. The board lists earners: [findTopEarners] keeps only players whose net
 * is positive, while [findEarnerRow] still returns the viewer's own row when
 * they are down, and [countAhead] ranks against everyone with a real result.
 *
 * Direct SQL rather than a materialised read model: the window is seven days and
 * the volume is small until the feature has traction. Promote to a `computed_at`
 * read model (the `trophy` pattern) only once this shows up in the slow-query
 * log — the caching layer in front of it buys a lot of headroom first.
 *
 * Aliases are quoted so Postgres preserves their case for the interface
 * projection.
 */
interface PuzzleLeaderboardRepository : Repository<PuzzleSession, String> {
    @Query(
        value = """
            SELECT p.user_id            AS "userId",
                   u.nickname           AS "nickname",
                   u.avatar_url         AS "avatarUrl",
                   u.title              AS "title",
                   u.rating             AS "rating",
                   sum(p.solved)        AS "solved",
                   sum(p.payout - s.stake) AS "earned"
            FROM puzzle_session_players p
            JOIN puzzle_sessions s ON s.id = p.session_id
            JOIN users u ON u.id = p.user_id
            WHERE s.settled_at > now() - make_interval(days => :days)
              AND s.stake > 0
              AND p.outcome <> 'REFUNDED'
            GROUP BY p.user_id, u.nickname, u.avatar_url, u.title, u.rating
            HAVING sum(p.payout - s.stake) > 0
            ORDER BY "earned" DESC, "solved" DESC
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findTopEarners(
        @Param("days") days: Int,
        @Param("limit") limit: Int,
    ): List<PuzzleEarnerRow>

    @Query(
        value = """
            SELECT p.user_id            AS "userId",
                   u.nickname           AS "nickname",
                   u.avatar_url         AS "avatarUrl",
                   u.title              AS "title",
                   u.rating             AS "rating",
                   sum(p.solved)        AS "solved",
                   sum(p.payout - s.stake) AS "earned"
            FROM puzzle_session_players p
            JOIN puzzle_sessions s ON s.id = p.session_id
            JOIN users u ON u.id = p.user_id
            WHERE s.settled_at > now() - make_interval(days => :days)
              AND s.stake > 0
              AND p.outcome <> 'REFUNDED'
              AND p.user_id = :userId
            GROUP BY p.user_id, u.nickname, u.avatar_url, u.title, u.rating
        """,
        nativeQuery = true,
    )
    fun findEarnerRow(
        @Param("days") days: Int,
        @Param("userId") userId: Long,
    ): PuzzleEarnerRow?

    /** How many users out-earned [userId] — their rank, without listing everyone. */
    @Query(
        value = """
            SELECT count(*) FROM (
                SELECT p.user_id, sum(p.payout - s.stake) AS earned
                FROM puzzle_session_players p
                JOIN puzzle_sessions s ON s.id = p.session_id
                WHERE s.settled_at > now() - make_interval(days => :days)
                  AND s.stake > 0
                  AND p.outcome <> 'REFUNDED'
                GROUP BY p.user_id
                HAVING sum(p.payout - s.stake) > :earned
            ) ahead
        """,
        nativeQuery = true,
    )
    fun countAhead(
        @Param("days") days: Int,
        @Param("earned") earned: BigDecimal,
    ): Long

    /** Payouts minus stakes over the last [days] for one user, refunds excluded. */
    @Query(
        value = """
            SELECT coalesce(sum(p.payout - s.stake), 0)
            FROM puzzle_session_players p
            JOIN puzzle_sessions s ON s.id = p.session_id
            WHERE s.settled_at > now() - make_interval(days => :days)
              AND s.stake > 0
              AND p.outcome <> 'REFUNDED'
              AND p.user_id = :userId
        """,
        nativeQuery = true,
    )
    fun sumEarned(
        @Param("days") days: Int,
        @Param("userId") userId: Long,
    ): BigDecimal

    /**
     * Seated players per mode among staked sessions that actually started in the
     * last [days]. Players, not sessions: a solo mode runs one session per
     * player and would win a session count by construction. [PuzzleModeSeatsRow.mode]
     * is the raw column, decoded by the caller.
     */
    @Query(
        value = """
            SELECT s.mode        AS "mode",
                   count(p.id)   AS "players"
            FROM puzzle_session_players p
            JOIN puzzle_sessions s ON s.id = p.session_id
            WHERE s.stake > 0
              AND s.started_at IS NOT NULL
              AND s.created_at > now() - make_interval(days => :days)
            GROUP BY s.mode
        """,
        nativeQuery = true,
    )
    fun countSeatedByMode(
        @Param("days") days: Int,
    ): List<PuzzleModeSeatsRow>
}
