package com.playchess2earn.chess.tournament

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query

/** How many accounts made one [pick] on one board. */
data class TournamentBoardVoteCount(
    val gameId: String,
    val pick: String,
    val count: Long,
)

/** One account's call on one board. */
data class TournamentBoardVoteOwnPick(
    val gameId: String,
    val pick: String,
)

interface TournamentBoardVoteRepository : JpaRepository<TournamentBoardVote, Long> {
    /**
     * Records [pick], or does nothing if this account has already voted on this
     * board — native and `ON CONFLICT DO NOTHING` for the reason
     * [TournamentVisitRepository.recordVisit] is: a caught constraint violation
     * still breaks the commit. Returns the rows inserted, 0 or 1.
     */
    @IgnorableReturnValue
    @Modifying
    @Query(
        value =
            "insert into tournament_board_votes (tournament_id, game_id, user_id, pick, created_at, updated_at) " +
                "values (:tournamentId, :gameId, :userId, :pick, now(), now()) " +
                "on conflict (game_id, user_id) do nothing",
        nativeQuery = true,
    )
    fun castVote(
        tournamentId: String,
        gameId: String,
        userId: Long,
        pick: String,
    ): Int

    /** The non-zero counts of each pick on each of [gameIds]. */
    @Query(
        "select new com.playchess2earn.chess.tournament.TournamentBoardVoteCount(v.gameId, cast(v.pick as string), count(v)) " +
            "from TournamentBoardVote v where v.gameId in :gameIds group by v.gameId, v.pick",
    )
    fun tally(gameIds: Collection<String>): List<TournamentBoardVoteCount>

    /** [userId]'s calls on whichever of [gameIds] it has voted on. */
    @Query(
        "select new com.playchess2earn.chess.tournament.TournamentBoardVoteOwnPick(v.gameId, cast(v.pick as string)) " +
            "from TournamentBoardVote v where v.userId = :userId and v.gameId in :gameIds",
    )
    fun findPicks(
        userId: Long,
        gameIds: Collection<String>,
    ): List<TournamentBoardVoteOwnPick>
}
