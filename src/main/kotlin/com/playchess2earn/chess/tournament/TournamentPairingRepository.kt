package com.playchess2earn.chess.tournament

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface TournamentPairingRepository : JpaRepository<TournamentPairing, Long> {
    fun findByGameId(gameId: String): TournamentPairing?

    /** Boards currently in play — the live board list and the board-number allocator. */
    fun findAllByTournamentIdAndFinishedAtIsNull(tournamentId: String): List<TournamentPairing>

    fun countByTournamentIdAndFinishedAtIsNull(tournamentId: String): Long

    /** Highest sequence issued so far; the next pairing takes this plus one. */
    @Query("select coalesce(max(p.sequence), 0) from TournamentPairing p where p.tournament.id = :tournamentId")
    fun maxSequence(tournamentId: String): Int

    /**
     * One player's finished games in play order — the score-chip sequence in the
     * standings, and the rematch-avoidance history.
     */
    @Query(
        """
        select p from TournamentPairing p
        where p.tournament.id = :tournamentId
          and (p.whiteUserId = :userId or p.blackUserId = :userId)
        order by p.sequence asc
        """,
    )
    fun findAllForPlayer(
        tournamentId: String,
        userId: Long,
    ): List<TournamentPairing>

    /** Every finished pairing, oldest first — the input to a full standings rebuild. */
    @Query(
        """
        select p from TournamentPairing p
        where p.tournament.id = :tournamentId
          and p.finishedAt is not null
        order by p.sequence asc
        """,
    )
    fun findFinished(tournamentId: String): List<TournamentPairing>
}
