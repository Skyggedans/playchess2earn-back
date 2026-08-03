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

    fun findBySessionIdAndUserId(
        sessionId: String,
        userId: Long,
    ): PuzzleSessionPlayer?

    fun countBySessionId(sessionId: String): Int
}
