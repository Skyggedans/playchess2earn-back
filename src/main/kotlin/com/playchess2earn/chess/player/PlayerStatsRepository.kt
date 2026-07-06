package com.playchess2earn.chess.player

import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param


/** Per-user win/draw/loss aggregates over finished games. */
interface PlayerStatsRow {
    val userId: Long
    val games: Long
    val wins: Long
    val draws: Long
    val losses: Long
}

/** A user's rating change from their most recent rated game. */
interface PlayerTrendRow {
    val userId: Long
    val delta: Int
}

/** One finished-game result ("W"/"D"/"L") for a user, most-recent first. */
interface PlayerStreakRow {
    val userId: Long
    val result: String
}

/** A user's (rounded) rating in the selected rating-type-bar category. */
interface PlayerCategoryRatingRow {
    val userId: Long
    val rating: Int
}

interface PlayerStatsRepository : Repository<User, Long> {

    /**
     * Aggregates finished-game results for [userIds] in a single grouped pass.
     * A win is a game whose [winnerSide] is the user's side; a null winner among
     * finished games is a draw. Aliases are quoted so Postgres preserves their
     * case for the interface projection. [statuses] are [com.playchess2earn.chess.game.GameStatus]
     * names (the finished set).
     */
    @Query(
        nativeQuery = true,
        value = """
            select
                u.id as "userId",
                count(g.id) as "games",
                count(g.id) filter (
                    where (g.winner_side = 'WHITE' and l.white_player_id = u.id)
                       or (g.winner_side = 'BLACK' and l.black_player_id = u.id)
                ) as "wins",
                count(g.id) filter (where g.winner_side is null) as "draws",
                count(g.id) filter (
                    where (g.winner_side = 'WHITE' and l.black_player_id = u.id)
                       or (g.winner_side = 'BLACK' and l.white_player_id = u.id)
                ) as "losses"
            from users u
            join lobby l on (l.white_player_id = u.id or l.black_player_id = u.id)
            join games g on g.id = l.id
            where u.id in (:userIds) and g.status in (:statuses)
            group by u.id
        """,
    )
    fun aggregateFor(
        @Param("userIds") userIds: Collection<Long>,
        @Param("statuses") statuses: Collection<String>,
    ): List<PlayerStatsRow>

    /**
     * Each user's rating delta from their most recent finished rated game (the
     * "trend"). Postgres DISTINCT ON keeps the latest row per user.
     */
    @Query(
        nativeQuery = true,
        value = """
            select distinct on (t.user_id) t.user_id as "userId", t.delta as "delta"
            from (
                select l.white_player_id as user_id, g.white_rating_delta as delta,
                       coalesce(g.updated_at, g.created_at) as at
                from games g join lobby l on l.id = g.id
                where g.status in (:statuses) and l.white_player_id in (:userIds)
                  and g.white_rating_delta is not null
                union all
                select l.black_player_id, g.black_rating_delta,
                       coalesce(g.updated_at, g.created_at)
                from games g join lobby l on l.id = g.id
                where g.status in (:statuses) and l.black_player_id in (:userIds)
                  and g.black_rating_delta is not null
            ) t
            order by t.user_id, t.at desc
        """,
    )
    fun latestTrendFor(
        @Param("userIds") userIds: Collection<Long>,
        @Param("statuses") statuses: Collection<String>,
    ): List<PlayerTrendRow>

    /**
     * Each user's last up-to-5 finished-game results, most-recent first (rn=1).
     * Result is from the user's own side: "W" win, "L" loss, "D" draw (no winner).
     */
    @Query(
        nativeQuery = true,
        value = """
            select ranked.user_id as "userId", ranked.result as "result"
            from (
                select rows.player_id as user_id, rows.result,
                       row_number() over (partition by rows.player_id order by rows.at desc) as rn
                from (
                    select l.white_player_id as player_id,
                        case when g.winner_side is null then 'D'
                             when g.winner_side = 'WHITE' then 'W' else 'L' end as result,
                        coalesce(g.updated_at, g.created_at) as at
                    from games g join lobby l on l.id = g.id
                    where g.status in (:statuses) and l.white_player_id in (:userIds)
                    union all
                    select l.black_player_id,
                        case when g.winner_side is null then 'D'
                             when g.winner_side = 'BLACK' then 'W' else 'L' end,
                        coalesce(g.updated_at, g.created_at)
                    from games g join lobby l on l.id = g.id
                    where g.status in (:statuses) and l.black_player_id in (:userIds)
                ) rows
            ) ranked
            where ranked.rn <= 5
            order by ranked.user_id, ranked.rn
        """,
    )
    fun latestFormFor(
        @Param("userIds") userIds: Collection<Long>,
        @Param("statuses") statuses: Collection<String>,
    ): List<PlayerStreakRow>

    /**
     * Each user's best (max) played rating in the rating-type-bar category —
     * matched on whichever of [variant] / [speed] is non-null (the other is
     * ignored). Only categories the user has actually played (games_count > 0)
     * count; users with none are simply absent from the result.
     */
    @Query(
        nativeQuery = true,
        value = """
            select ur.user_id as "userId", cast(round(max(ur.rating)) as int) as "rating"
            from user_ratings ur
            where ur.user_id in (:userIds)
              and ur.games_count > 0
              and (cast(:variant as varchar) is null or ur.variant = cast(:variant as varchar))
              and (cast(:speed as varchar) is null or ur.speed = cast(:speed as varchar))
            group by ur.user_id
        """,
    )
    fun categoryRatingsFor(
        @Param("userIds") userIds: Collection<Long>,
        @Param("variant") variant: String?,
        @Param("speed") speed: String?,
    ): List<PlayerCategoryRatingRow>
}
