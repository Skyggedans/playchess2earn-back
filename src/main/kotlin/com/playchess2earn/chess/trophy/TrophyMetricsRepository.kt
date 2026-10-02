package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.game.ROUND_SEATS_OF_USER
import com.playchess2earn.chess.user.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param


/** The opponent a user has faced most, and how many rounds that was. */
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
 * Every one counts rounds (EG-490), from the `seat` rows of `RoundSeatSql`: a
 * staked series of four rounds is four games played, four results and four
 * meetings with the same rival. A round a fair-play verdict annulled (result
 * `A`) is a game played and neither a win nor a loss.
 *
 * `statuses` is always [com.playchess2earn.chess.game.GameStatus.FINISHED] names
 * — note that is a *set* (FINISH/TIMEOUT/DRAW/RESIGN/FORFEIT), not a single status.
 */
interface TrophyMetricsRepository : Repository<User, Long> {

    /**
     * The longest run of consecutive wins in rated rounds (gaps-and-islands).
     *
     * Both `row_number()`s are computed over the player's whole stream of rated
     * rounds, so subtracting them yields an island id that is constant exactly
     * while `is_win` does not change. A draw, a loss or an annulled round ends
     * the run.
     *
     * The players catalog's `PlayerStats.lastForm` cannot serve this: it is
     * hard-capped at the last five games.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select coalesce(max(runs.run_len), 0)
            from (
                select count(*) as run_len
                from (
                    select w.is_win,
                           row_number() over (order by w.at, w.game_id, w.round_number)
                               - row_number() over (
                                   partition by w.is_win order by w.at, w.game_id, w.round_number
                               ) as grp
                    from (
                        select s.played_at as at, s.game_id, s.round_number, s.result = 'W' as is_win
                        from seat s
                        where s.bet > 0 and s.opponent_id is not null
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
     * Total rated rounds played. Distinct from
     * [com.playchess2earn.chess.game.GameRoundRepository.countRoundsOfPlayer],
     * which does not filter on the stake.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select count(*) from seat s
            where s.bet > 0 and s.opponent_id is not null
        """,
    )
    fun ratedGamesPlayed(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Rounds finished between midnight and 05:00 **UTC**.
     *
     * No per-user timezone is stored anywhere, so this cannot mean the player's
     * local midnight; the client's copy says UTC for that reason, and the hour
     * is read in UTC whatever zone the database session is in. Casual rounds
     * count — playing late is dedication regardless of stake.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select count(*) from seat s
            where extract(hour from s.played_at at time zone 'UTC') between 0 and 4
        """,
    )
    fun lateNightGames(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Staked rounds won. A game fact, not a money fact — so it works with no
     * wallet, unlike the winnings High Roller wants. An annulled round is not
     * a win.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select count(*) from seat s
            where s.bet > 0 and s.result = 'W'
        """,
    )
    fun stakedGamesWon(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * Rounds played against any of [friendIds].
     *
     * Callers must skip this when the user has no friends: Postgres rejects an
     * empty `in ()` list as a syntax error.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select count(*) from seat s
            where s.opponent_id in (:friendIds)
        """,
    )
    fun gamesAgainstFriends(
        @Param("userId") userId: Long,
        @Param("friendIds") friendIds: Collection<Long>,
        @Param("statuses") statuses: Collection<String>,
    ): Long

    /**
     * The single opponent this user has faced most, with the round count.
     *
     * Returns a list so an opponent-less user yields an empty one rather than a
     * null row; callers take the first.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select u.nickname as "nickname", count(*) as "games"
            from seat s
            join users u on u.id = s.opponent_id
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
     * Games the user lost a round of and said "good game" in.
     *
     * Per game, not per round: a chat message belongs to the game's room and
     * names no round, so it cannot say which loss it answered. A game counts
     * once if any of its rounds was this player's loss — an annulled round is
     * not one.
     *
     * Matching free text is fragile, unlocalised and trivially gamed. It is the
     * only signal available today; the real fix is a GG quick-chat button
     * writing a `system_code`, after which this collapses to an exact match on
     * that code. Counted per game (`distinct`) so repeating "gg" cannot inflate.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            select count(distinct m.lobby_game_id)
            from chat_messages m
            where m.from_user_id = :userId
              and m.type = 'IN_GAME'
              and lower(trim(m.content)) in ('gg', 'gg wp', 'ggwp', 'good game', 'gg!', 'wp')
              and m.lobby_game_id in (select s.game_id from seat s where s.result = 'L')
        """,
    )
    fun goodGamesAfterLoss(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): Long
}
