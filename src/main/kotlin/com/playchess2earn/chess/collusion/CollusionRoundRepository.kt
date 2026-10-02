package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.game.GameRound
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

/** One concluded round, flattened across `game_rounds`, `games` and `lobby`. */
interface ConcludedRound {
    fun getGameId(): String

    fun getRoundNumber(): Int

    fun getStatus(): String

    fun getFen(): String?

    fun getEvaluationCp(): Int?

    fun getEvaluationMate(): Int?

    fun getWinnerSide(): String?

    fun getHalfMoves(): Int

    fun getConcludedBy(): String?

    fun getWhiteNickname(): String?

    fun getBlackNickname(): String?

    fun getWhitePlayerId(): Long?

    fun getBlackPlayerId(): Long?

    fun getBet(): java.math.BigDecimal?
}

/**
 * Reads concluded rounds for the collusion scan.
 *
 * Native and spanning three tables because that is where the data is: the round
 * carries the outcome, the evaluation and who sat where in it, `lobby` the
 * stake. Nicknames alone are not enough — they can be changed, so the round's
 * seats carry the *accounts* too. They are the round's own, not the game's:
 * every rematch swaps the colours (EG-501). A round an older build wrote
 * without them reads the game's and the lobby's, which seat it as it was.
 *
 * Bound to [GameRound] purely so Spring Data has an entity to hang the
 * repository on; every query here is native and read-only.
 */
interface CollusionRoundRepository : JpaRepository<GameRound, Long> {
    @Query(
        nativeQuery = true,
        value = """
            SELECT r.game_id        AS gameId,
                   r.number         AS roundNumber,
                   r.status         AS status,
                   r.fen            AS fen,
                   r.evaluation_cp  AS evaluationCp,
                   r.evaluation_mate AS evaluationMate,
                   r.winner_side    AS winnerSide,
                   r.half_moves     AS halfMoves,
                   r.concluded_by   AS concludedBy,
                   coalesce(r.white_player_nickname, g.white_player_nickname) AS whiteNickname,
                   coalesce(r.black_player_nickname, g.black_player_nickname) AS blackNickname,
                   coalesce(r.white_player_id, l.white_player_id) AS whitePlayerId,
                   coalesce(r.black_player_id, l.black_player_id) AS blackPlayerId,
                   l.bet            AS bet
            FROM game_rounds r
            JOIN games g ON g.id = r.game_id
            JOIN lobby l ON l.id = r.game_id
            WHERE r.ended_at >= :since
              AND r.status IN (:statuses)
              AND l.bet > :minBet
            ORDER BY r.ended_at DESC
            LIMIT :limit
        """,
    )
    fun findConcludedRounds(
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Instant,
        @Param("minBet") minBet: java.math.BigDecimal,
        @Param("limit") limit: Int,
    ): List<ConcludedRound>
}
