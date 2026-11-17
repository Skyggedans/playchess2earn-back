package com.playchess2earn.chess.tournament

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant

interface TournamentPlayerRepository : JpaRepository<TournamentPlayer, Long> {
    fun findByTournamentIdAndUserId(
        tournamentId: String,
        userId: Long,
    ): TournamentPlayer?

    fun existsByTournamentIdAndUserId(
        tournamentId: String,
        userId: Long,
    ): Boolean

    fun countByTournamentId(tournamentId: String): Long

    fun findAllByTournamentId(tournamentId: String): List<TournamentPlayer>

    /**
     * Registration counts for a whole page of schedule rows in one query.
     * Counting per row would put twenty round trips behind one lobby screen.
     */
    @Query(
        """
        select p.tournament.id as tournamentId, count(p) as total
        from TournamentPlayer p
        where p.tournament.id in :tournamentIds
        group by p.tournament.id
        """,
    )
    fun countsByTournamentIds(tournamentIds: Collection<String>): List<TournamentPlayerCountRow>

    /**
     * The scheduled events [userId] is still entered in that start in
     * `[from, to)`, soonest first — the weekly digest's "coming up" (EG-765).
     * A withdrawn entry is not one; a paused player is still entered.
     */
    @Query(
        """
        select p.tournament from TournamentPlayer p
        where p.user.id = :userId
          and p.status <> com.playchess2earn.chess.tournament.TournamentPlayerStatus.WITHDRAWN
          and p.tournament.status = com.playchess2earn.chess.tournament.TournamentStatus.SCHEDULED
          and p.tournament.startsAt >= :from and p.tournament.startsAt < :to
        order by p.tournament.startsAt, p.tournament.id
        """,
    )
    fun findUpcomingOfPlayer(
        userId: Long,
        from: Instant,
        to: Instant,
        pageable: Pageable,
    ): List<Tournament>

    /** Which of [tournamentIds] the viewer is registered for — the lobby's crown marker. */
    @Query(
        """
        select p.tournament.id from TournamentPlayer p
        where p.tournament.id in :tournamentIds and p.user.id = :userId
        """,
    )
    fun joinedTournamentIds(
        tournamentIds: Collection<String>,
        userId: Long,
    ): List<String>

    /**
     * The standings order, and the only ordering settlement is allowed to use:
     * points, then the FAQ's "tournament performance" tie-break, then join order
     * so the sequence is total and identical on every node.
     *
     * Before the first game every row is at zero points, which makes this the
     * rating seed order too — the same query serves the pre-start players list.
     */
    @Query(
        """
        select p from TournamentPlayer p
        where p.tournament.id = :tournamentId
        order by p.points desc, p.performanceSum desc, p.seedRating desc, p.joinedAt asc, p.id asc
        """,
    )
    fun findRanked(
        tournamentId: String,
        pageable: Pageable,
    ): Page<TournamentPlayer>

    @Query(
        """
        select p from TournamentPlayer p
        where p.tournament.id = :tournamentId
          and lower(p.user.nickname) like lower(concat('%', :query, '%'))
        order by p.points desc, p.performanceSum desc, p.seedRating desc, p.joinedAt asc, p.id asc
        """,
    )
    fun searchRanked(
        tournamentId: String,
        query: String,
        pageable: Pageable,
    ): Page<TournamentPlayer>

    /**
     * A player's 1-based place in the standings, counted as "how many rows sort
     * strictly ahead of me, plus one". Counting rather than paging the whole
     * field is what keeps "my rank" cheap in a 400-player arena.
     */
    @Query(
        """
        select count(p) + 1 from TournamentPlayer p
        where p.tournament.id = :tournamentId
          and (
                p.points > :points
                or (p.points = :points and p.performanceSum > :performanceSum)
                or (p.points = :points and p.performanceSum = :performanceSum and p.seedRating > :seedRating)
                or (
                     p.points = :points and p.performanceSum = :performanceSum
                     and p.seedRating = :seedRating and p.id < :playerId
                   )
              )
        """,
    )
    fun rankOf(
        tournamentId: String,
        points: Int,
        performanceSum: Long,
        seedRating: Int,
        playerId: Long,
    ): Long

    /**
     * The tournament leaderboard: who has earned the most across the schedule.
     *
     * Ranked on points rather than prize money, so a free arena counts for the
     * same as a paid one — this is a board about playing, not about spending.
     * Optionally narrowed to one speed, which is what the design's per-speed
     * tabs select.
     */
    @Query(
        """
        select p.user.id                        as userId,
               p.user.nickname                  as nickname,
               p.user.avatarUrl                 as avatarUrl,
               p.user.title                     as title,
               max(p.seedRating)                as rating,
               count(p)                         as tournaments,
               sum(p.points)                    as points,
               sum(case when p.place = 1 then 1 else 0 end) as wins,
               sum(p.prize)                     as prize
        from TournamentPlayer p
        where p.tournament.status = com.playchess2earn.chess.tournament.TournamentStatus.COMPLETED
          and (:speed is null or p.tournament.speed = :speed)
        group by p.user.id, p.user.nickname, p.user.avatarUrl, p.user.title
        order by sum(p.points) desc, count(p) desc, p.user.id asc
        """,
    )
    fun findLeaderboard(
        speed: com.playchess2earn.chess.shared.chess.Speed?,
        pageable: Pageable,
    ): List<TournamentRecordRow>

    /** One player's own record, per speed — the design's stats grid. */
    @Query(
        """
        select p.tournament.speed as speed,
               count(p)           as tournaments,
               sum(p.points)      as points,
               sum(case when p.place = 1 then 1 else 0 end) as wins,
               sum(p.prize)       as prize
        from TournamentPlayer p
        where p.user.id = :userId
          and p.tournament.status = com.playchess2earn.chess.tournament.TournamentStatus.COMPLETED
        group by p.tournament.speed
        """,
    )
    fun findMyRecord(userId: Long): List<TournamentSpeedRecordRow>

    /**
     * The medians behind the stats grid, per speed.
     *
     * Medians, not means, because the design says so and it is right: one
     * 400-player arena you scraped into would drag a mean rank average around
     * for the rest of the season.
     *
     * `rank_pct` is the placement as a percentage of the field — 3rd of 100 is
     * 3%, 10th of 1000 is 1% — so a result is comparable across events of
     * wildly different size. Lower is better.
     *
     * Native because `percentile_cont` has no JPQL spelling. Only rows with a
     * settled place count: a tournament you entered and never played has no
     * placement to average.
     */
    @Query(
        value = """
        select t.speed as speed,
               percentile_cont(0.5) within group (order by tp.points) as pointsMedian,
               percentile_cont(0.5) within group (
                 order by tp.place * 100.0 / nullif(f.total, 0)
               ) as rankPctMedian
        from tournament_players tp
        join tournaments t on t.id = tp.tournament_id
        join (
          select tournament_id, count(*) as total
          from tournament_players
          group by tournament_id
        ) f on f.tournament_id = tp.tournament_id
        where tp.user_id = :userId
          and t.status = 'COMPLETED'
          and tp.place is not null
        group by t.speed
        """,
        nativeQuery = true,
    )
    fun findMyMedians(userId: Long): List<TournamentMedianRow>

    /** The same two medians across every speed at once — the grid's Total column. */
    @Query(
        value = """
        select percentile_cont(0.5) within group (order by tp.points) as pointsMedian,
               percentile_cont(0.5) within group (
                 order by tp.place * 100.0 / nullif(f.total, 0)
               ) as rankPctMedian
        from tournament_players tp
        join tournaments t on t.id = tp.tournament_id
        join (
          select tournament_id, count(*) as total
          from tournament_players
          group by tournament_id
        ) f on f.tournament_id = tp.tournament_id
        where tp.user_id = :userId
          and t.status = 'COMPLETED'
          and tp.place is not null
        """,
        nativeQuery = true,
    )
    fun findMyOverallMedians(userId: Long): TournamentMedianTotalRow?
}

/** One speed's medians, projected out of the native percentile query. */
interface TournamentMedianRow {
    fun getSpeed(): String

    fun getPointsMedian(): Double?

    fun getRankPctMedian(): Double?
}

/** The same, across every speed. */
interface TournamentMedianTotalRow {
    fun getPointsMedian(): Double?

    fun getRankPctMedian(): Double?
}

/** One `(speed)` bucket of a player's own tournament record. */
interface TournamentSpeedRecordRow {
    fun getSpeed(): com.playchess2earn.chess.shared.chess.Speed

    fun getTournaments(): Long

    fun getPoints(): Long

    fun getWins(): Long

    fun getPrize(): java.math.BigDecimal?
}

/**
 * One player's tournament record, aggregated across every event they finished.
 *
 * Only completed tournaments count: a running arena has no final placement, and
 * a cancelled one never happened.
 */
interface TournamentRecordRow {
    fun getUserId(): Long

    fun getNickname(): String

    fun getAvatarUrl(): String?

    fun getTitle(): String?

    fun getRating(): Int

    fun getTournaments(): Long

    fun getPoints(): Long

    fun getWins(): Long

    fun getPrize(): java.math.BigDecimal?
}

/** One tournament's registration count, projected out of the batch count query. */
interface TournamentPlayerCountRow {
    fun getTournamentId(): String

    fun getTotal(): Long
}
