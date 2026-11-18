package com.playchess2earn.chess.puzzle

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PuzzleSessionPlayerRepository : JpaRepository<PuzzleSessionPlayer, Long> {
    /**
     * Every seat in a session, with the player loaded.
     *
     * The fetch join is not an optimisation detail. Every caller immediately
     * reads `user.nickname` and `user.avatarUrl` to build a scoreboard, and
     * without it each row costs a second SELECT — a 24-seat tournament pays 24
     * of them on **every scored move**, since that is when the scoreboard is
     * broadcast.
     *
     * `order by p.seat` makes the row order stable between consecutive
     * broadcasts; an unordered query let the standings list reshuffle under the
     * viewer between two updates with identical scores.
     */
    @Query(
        """
            select p from PuzzleSessionPlayer p
            join fetch p.user
            where p.session.id = :sessionId
            order by p.seat
        """,
    )
    fun findBySessionId(
        @Param("sessionId") sessionId: String,
    ): List<PuzzleSessionPlayer>

    /**
     * Every seat at every one of [sessionIds], players loaded, in one query.
     *
     * The hub's live strip reads the opener's name and title for up to eight
     * tables on every load; one [findBySessionId] per table would be eight
     * round trips where one will do. The session is fetched too so callers can
     * group by `session.id` without a lazy dereference per row. Ordered by
     * session then seat, so the first row of a group is the opener.
     */
    @Query(
        """
            select p from PuzzleSessionPlayer p
            join fetch p.session s
            join fetch p.user
            where s.id in :sessionIds
            order by s.id, p.seat
        """,
    )
    fun findBySessionIdIn(
        @Param("sessionIds") sessionIds: Collection<String>,
    ): List<PuzzleSessionPlayer>

    fun findBySessionIdAndUserId(
        sessionId: String,
        userId: Long,
    ): PuzzleSessionPlayer?

    fun countBySessionId(sessionId: String): Int

    /** How many seats are still playing — zero closes a finished-early field. */
    fun countBySessionIdAndFinishedAtIsNull(sessionId: String): Long
}
