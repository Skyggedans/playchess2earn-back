package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.game.GameRound
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant

/** Two accounts and what happened across the boards they shared. */
interface PairAggregate {
    fun getLowId(): Long

    fun getHighId(): Long

    /** Boards, not games — a rematch series is one lobby row and many rounds. */
    fun getBoards(): Int

    fun getDistinctGames(): Int

    fun getChallengeBoards(): Int

    /** Decisive boards won by the lower-numbered account. */
    fun getLowWins(): Int

    fun getDecisiveBoards(): Int

    fun getDraws(): Int

    fun getStakeSum(): BigDecimal?
}

/** One account's total staked activity in the window, for concentration. */
interface PlayerBoardCount {
    fun getUserId(): Long

    fun getBoards(): Int
}

/** A board the pair played, so the money and the play quality can be looked up. */
interface PairBoard {
    fun getGameId(): String

    fun getRoundNumber(): Int

    fun getWinnerSide(): String?

    fun getWhitePlayerId(): Long?

    fun getBlackPlayerId(): Long?
}

/** Net money a user took out of a set of settled games. */
interface UserNetFlow {
    fun getUserId(): Long

    fun getNet(): BigDecimal?
}

/**
 * Pair enumeration and the aggregates behind the win-trading signal.
 *
 * **Everything counts `game_rounds`, never `games`.** Confirming a rematch
 * increments the round on the same lobby row, so a twelve-game session between
 * two accounts is a single `games` row — counting those undercounts how much two
 * people actually played by however many rematches they took.
 *
 * Bound to [GameRound] purely to give Spring Data an entity; every query is
 * native and read-only.
 */
interface CollusionPairRepository : JpaRepository<GameRound, Long> {
    /**
     * Pairs who played each other for stakes in the window, busiest first.
     *
     * Wins are attributed to the **lower-numbered account** rather than to a
     * colour, because the two swap seats between boards and a per-colour tally
     * would say nothing about either player. Who sat on the winning side is the
     * round's own record (EG-501): the lobby seats the pair as the latest
     * round has them, and pairs them — the same two accounts either way.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT least(l.white_player_id, l.black_player_id)    AS lowId,
                   greatest(l.white_player_id, l.black_player_id) AS highId,
                   count(*)                                       AS boards,
                   count(DISTINCT r.game_id)                      AS distinctGames,
                   count(*) FILTER (WHERE l.type = 'CHALLENGE')   AS challengeBoards,
                   count(*) FILTER (
                       WHERE (r.winner_side = 'WHITE'
                              AND coalesce(r.white_player_id, l.white_player_id)
                                  = least(l.white_player_id, l.black_player_id))
                          OR (r.winner_side = 'BLACK'
                              AND coalesce(r.black_player_id, l.black_player_id)
                                  = least(l.white_player_id, l.black_player_id))
                   )                                              AS lowWins,
                   count(*) FILTER (WHERE r.winner_side IS NOT NULL) AS decisiveBoards,
                   count(*) FILTER (WHERE r.status = 'DRAW')      AS draws,
                   sum(l.bet)                                     AS stakeSum
            FROM game_rounds r
            JOIN lobby l ON l.id = r.game_id
            WHERE r.ended_at >= :since
              AND r.status IN (:statuses)
              AND l.bet > 0
              AND l.white_player_id IS NOT NULL
              AND l.black_player_id IS NOT NULL
              AND l.white_player_id <> l.black_player_id
            GROUP BY 1, 2
            HAVING count(*) >= :minBoards
            ORDER BY count(*) DESC
            LIMIT :limit
        """,
    )
    fun findPairs(
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Instant,
        @Param("minBoards") minBoards: Int,
        @Param("limit") limit: Int,
    ): List<PairAggregate>

    /**
     * Every account's total staked boards in the window.
     *
     * The denominator for concentration: playing somebody six times means one
     * thing for a player whose only six boards those were, and another for one
     * who played five hundred.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT p.user_id AS userId, count(*) AS boards
            FROM (
                SELECT l.white_player_id AS user_id FROM game_rounds r
                JOIN lobby l ON l.id = r.game_id
                WHERE r.ended_at >= :since AND r.status IN (:statuses) AND l.bet > 0
                  AND l.white_player_id IS NOT NULL
                UNION ALL
                SELECT l.black_player_id FROM game_rounds r
                JOIN lobby l ON l.id = r.game_id
                WHERE r.ended_at >= :since AND r.status IN (:statuses) AND l.bet > 0
                  AND l.black_player_id IS NOT NULL
            ) p
            GROUP BY p.user_id
        """,
    )
    fun findStakedBoardCounts(
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Instant,
    ): List<PlayerBoardCount>

    /**
     * The individual boards a pair played, for the money and quality lookups,
     * each seated as it was played (EG-501).
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT r.game_id          AS gameId,
                   r.number           AS roundNumber,
                   r.winner_side      AS winnerSide,
                   coalesce(r.white_player_id, l.white_player_id) AS whitePlayerId,
                   coalesce(r.black_player_id, l.black_player_id) AS blackPlayerId
            FROM game_rounds r
            JOIN lobby l ON l.id = r.game_id
            WHERE r.ended_at >= :since
              AND r.status IN (:statuses)
              AND l.bet > 0
              AND ((l.white_player_id = :a AND l.black_player_id = :b)
                OR (l.white_player_id = :b AND l.black_player_id = :a))
            ORDER BY r.ended_at DESC
        """,
    )
    fun findPairBoards(
        @Param("a") a: Long,
        @Param("b") b: Long,
        @Param("statuses") statuses: Collection<String>,
        @Param("since") since: Instant,
    ): List<PairBoard>

    /**
     * Net money each account took out of a set of games.
     *
     * **Empty while `money.enforce` is false** — with settlement switched off
     * `balance_transactions` contains no game rows at all, so this returns
     * nothing and the money signal stays null rather than reading as zero. A
     * draw also writes no WIN/LOSS rows, so draw-heavy pairs are money-invisible
     * even after enforcement is on.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT bt.user_id AS userId, sum(bt.amount) AS net
            FROM balance_transactions bt
            WHERE bt.reference_type = 'LobbyGame'
              AND bt.reference_id IN (:gameIds)
              AND bt.type IN ('GAME_WIN', 'GAME_LOSS')
            GROUP BY bt.user_id
        """,
    )
    fun findNetFlow(
        @Param("gameIds") gameIds: Collection<String>,
    ): List<UserNetFlow>
}
