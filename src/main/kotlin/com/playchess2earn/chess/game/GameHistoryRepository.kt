package com.playchess2earn.chess.game

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal

/** One finished round from one player's seat in it, with what it moved for them. */
interface HistoryRoundRow {
    val gameId: String
    val roundNumber: Int
    val roundCount: Int
    val variant: String
    val timeLimit: String
    val timeBase: Int
    val timeIncrement: Int
    val gameType: String
    val bet: BigDecimal
    val side: String
    val winnerSide: String?
    val annulled: Boolean
    val opponentNickname: String?
    val opponentRating: Int?
    val ratingDelta: Int?
    val money: BigDecimal
    val settled: Boolean?
    val playedAt: Long
    val tournamentName: String?
    val opponentTitle: String?
    val finalFen: String?
    val lastMove: String?
    val plyCount: Int
    val conclusionReason: String?
    val opponentIsBot: Boolean
}

/**
 * The game history's one read: every finished round a player sat in, newest
 * first, in a single statement — the rounds, their games, their lobbies, the
 * opponents and the ledger together, so a heavy history is still one query.
 *
 * A `Repository` rather than a `JpaRepository`: this reads rounds from a seat's
 * point of view and has no business saving one.
 */
interface GameHistoryRepository : Repository<GameRound, GameRoundId> {
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_MONEY_OF_USER_WITH_BOTS
            SELECT m.game_id                                    AS "gameId",
                   m.round_number                               AS "roundNumber",
                   m.round_count                                AS "roundCount",
                   m.variant                                    AS "variant",
                   m.time_limit                                 AS "timeLimit",
                   m.time_base                                  AS "timeBase",
                   m.time_increment                             AS "timeIncrement",
                   m.game_type                                  AS "gameType",
                   m.bet                                        AS "bet",
                   m.side                                       AS "side",
                   m.winner_side                                AS "winnerSide",
                   m.annulled                                   AS "annulled",
                   coalesce(u.nickname, m.opponent_nickname)    AS "opponentNickname",
                   u.rating                                     AS "opponentRating",
                   m.rating_delta                               AS "ratingDelta",
                   m.delta                                      AS "money",
                   m.settled                                    AS "settled",
                   cast(extract(epoch FROM m.played_at) * 1000 AS bigint) AS "playedAt",
                   t.name                                       AS "tournamentName",
                   u.title                                      AS "opponentTitle",
                   gr.fen                                       AS "finalFen",
                   mv.last_uci                                  AS "lastMove",
                   cast(mv.plies AS int)                        AS "plyCount",
                   gr.conclusion_reason                         AS "conclusionReason",
                   EXISTS (
                       SELECT 1 FROM user_roles ub
                        WHERE ub.user_id = m.opponent_id AND ub.roles = 'BOT'
                   )                                            AS "opponentIsBot"
              FROM money m
              LEFT JOIN users u ON u.id = m.opponent_id
              -- The lobby again, for the one column the seat CTE does not
              -- carry: four CTEs share those columns, and three other readers
              -- share them, so the join belongs to the reader that wants it.
              LEFT JOIN lobby lb ON lb.id = m.game_id
              LEFT JOIN tournaments t ON t.id = lb.tournament_id
              -- How the board ended (EG-814), for the mini board the profile
              -- draws on hover: the round's own position and reason, and its
              -- moves counted and the last one read off the moves' key.
              LEFT JOIN game_rounds gr ON gr.game_id = m.game_id AND gr.number = m.round_number
              CROSS JOIN LATERAL (
                   SELECT count(*)                                        AS plies,
                          (array_agg(x.uci ORDER BY x.number DESC))[1]   AS last_uci
                     FROM moves x
                    WHERE x.game_id = m.game_id
                      AND x.round_number = m.round_number
              ) mv
             ORDER BY m.played_at DESC, m.game_id DESC, m.round_number DESC
        """,
    )
    fun findRoundsOfPlayer(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): List<HistoryRoundRow>
}
