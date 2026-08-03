package com.playchess2earn.chess.tournament

import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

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
}

/** One tournament's registration count, projected out of the batch count query. */
interface TournamentPlayerCountRow {
    fun getTournamentId(): String

    fun getTotal(): Long
}
