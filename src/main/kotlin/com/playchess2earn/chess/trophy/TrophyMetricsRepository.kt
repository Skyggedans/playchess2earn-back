package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param


/** The opponent a user has faced most, and how many games that was. */
interface RivalRow {
    val nickname: String
    val games: Long
}

/**
 * The game-history aggregates behind the trophies, as native queries.
 *
 * These are the expensive half of the feature — each one walks a player's whole
 * history — which is why `trophy_progress` caches their results rather than
 * running them per profile view. Aliases are quoted so Postgres preserves their
 * case for the interface projections, matching [com.playchess2earn.chess.player.PlayerStatsRepository].
 *
 * `statuses` is always [com.playchess2earn.chess.game.GameStatus.FINISHED] names
 * — note that is a *set* (FINISH/TIMEOUT/DRAW/RESIGN), not a single status.
 */
interface TrophyMetricsRepository : Repository<User, Long> {

    /**
     * The longest run of consecutive wins in rated games (gaps-and-islands).
     *
     * Both `row_number()`s are computed over the *combined* white+black stream,
     * so subtracting them yields an island id that is constant exactly while
     * `is_win` does not change. A draw or a loss ends the run.
     *
     * [com.playchess2earn.chess.player.PlayerStatsRepository.latestFormFor]
     * cannot serve this: it is hard-capped at the last five games.
     */
    @Query(
        nativeQuery = true,
        value = """
            select coalesce(max(runs.run_len), 0)
            from (
                select count(*) as run_len
                from (
                    select w.is_win,
                           row_number() over (order by w.at)
                               - row_number() over (partition by w.is_win order by w.at) as grp
                    from (
                        select coalesce(g.updated_at, g.created_at) as at,
                               coalesce(g.winner_side = 'WHITE', false) as is_win
                        from games g join lobby l on l.id = g.id
                        where g.status in (:statuses) and l.bet > 0
                          and l.white_player_id = :userId and l.black_player_id is not null
                        union all
                        select coalesce(g.updated_at, g.created_at),
                               coalesce(g.winner_side = 'BLACK', false)
                        from games g join lobby l on l.id = g.id
                        where g.status in (:statuses) and l.bet > 0
                          and l.black_player_id = :userId and l.white_player_id is not null
                    ) w
                ) t
                where t.is_win
                group by t.grp
            ) runs
        """,
    )
    fun longestWinStreak(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Total rated games played. Distinct from
     * [com.playchess2earn.chess.game.GameRepository.countByUserAndStatuses],
     * which does not filter on the stake.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(*)
            from games g join lobby l on l.id = g.id
            where g.status in (:statuses) and l.bet > 0
              and l.white_player_id is not null and l.black_player_id is not null
              and (l.white_player_id = :userId or l.black_player_id = :userId)
        """,
    )
    fun ratedGamesPlayed(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Games finished between midnight and 05:00 **UTC**.
     *
     * No per-user timezone is stored anywhere, so this cannot mean the player's
     * local midnight; the client's copy says UTC for that reason. Casual games
     * count — playing late is dedication regardless of stake.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(*)
            from games g join lobby l on l.id = g.id
            where g.status in (:statuses)
              and (l.white_player_id = :userId or l.black_player_id = :userId)
              and extract(hour from coalesce(g.updated_at, g.created_at)) between 0 and 4
        """,
    )
    fun lateNightGames(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Staked games won. A game fact, not a money fact — so it works with no
     * wallet, unlike the winnings High Roller wants.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(*)
            from games g join lobby l on l.id = g.id
            where g.status in (:statuses) and l.bet > 0
              and ((l.white_player_id = :userId and g.winner_side = 'WHITE')
                or (l.black_player_id = :userId and g.winner_side = 'BLACK'))
        """,
    )
    fun stakedGamesWon(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Games played against any of [friendIds].
     *
     * Callers must skip this when the user has no friends: Postgres rejects an
     * empty `in ()` list as a syntax error.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(*)
            from games g join lobby l on l.id = g.id
            where g.status in (:statuses)
              and ((l.white_player_id = :userId and l.black_player_id in (:friendIds))
                or (l.black_player_id = :userId and l.white_player_id in (:friendIds)))
        """,
    )
    fun gamesAgainstFriends(
        @Param("userId") userId: Long,
        @Param("friendIds") friendIds: Collection<Long>,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * The single opponent this user has faced most, with the game count.
     *
     * Returns a list so an opponent-less user yields an empty one rather than a
     * null row; callers take the first.
     */
    @Query(
        nativeQuery = true,
        value = """
            select u.nickname as "nickname", count(*) as "games"
            from games g
            join lobby l on l.id = g.id
            join users u on u.id = case
                when l.white_player_id = :userId then l.black_player_id
                else l.white_player_id
            end
            where g.status in (:statuses)
              and (l.white_player_id = :userId or l.black_player_id = :userId)
            group by u.nickname
            order by count(*) desc, u.nickname
            limit 1
        """,
    )
    fun topRival(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): List<RivalRow>

    /**
     * Games the user lost and said "good game" in.
     *
     * Matching free text is fragile, unlocalised and trivially gamed. It is the
     * only signal available today; the real fix is a GG quick-chat button
     * writing a `system_code`, after which this collapses to an exact match on
     * that code. Counted per game (`distinct`) so repeating "gg" cannot inflate.
     */
    @Query(
        nativeQuery = true,
        value = """
            select count(distinct m.lobby_game_id)
            from chat_messages m
            join games g on g.id = m.lobby_game_id
            join lobby l on l.id = g.id
            where m.from_user_id = :userId
              and m.type = 'IN_GAME'
              and g.status in (:statuses)
              and lower(trim(m.content)) in ('gg', 'gg wp', 'ggwp', 'good game', 'gg!', 'wp')
              and ((l.white_player_id = :userId and g.winner_side = 'BLACK')
                or (l.black_player_id = :userId and g.winner_side = 'WHITE'))
        """,
    )
    fun goodGamesAfterLoss(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long
}
