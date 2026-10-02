package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.util.Date

/** [ProfileStatsSeat] as the native query returns it, before its enums are read. */
interface ProfileStatsRoundRow {
    val gameId: String
    val roundNumber: Int
    val playedAt: Long
    val side: String
    val winnerSide: String?
    val annulled: Boolean
    val status: String
    val bet: BigDecimal
    val gameType: String
    val variant: String
    val timeLimit: String
    val timeBase: Int
    val timeIncrement: Int
    val durationMs: Long?
    val opponentNickname: String?
    val ratingDelta: Int?
}

/**
 * The one read behind the profile's detailed statistics panel: every finished
 * round the player sat in (EG-490), from the seat they had in it.
 *
 * A projection rather than an entity load — see [ProfileStatsSeat] for why that
 * is not an optimisation but a requirement.
 */
interface ProfileStatsRepository : Repository<GameRound, GameRoundId> {
    /**
     * Every finished round the user played, oldest first.
     *
     * Ordered because half the panel is about sequence — streaks, games in a
     * row, sessions — and re-sorting a few thousand rows in Kotlin to recover an
     * order the database can hand over for free is work for nothing.
     */
    @Query(
        nativeQuery = true,
        value = """
            WITH $ROUND_SEATS_OF_USER
            SELECT s.game_id                                  AS "gameId",
                   s.round_number                             AS "roundNumber",
                   cast(extract(epoch FROM s.played_at) * 1000 AS bigint) AS "playedAt",
                   s.side                                     AS "side",
                   s.winner_side                              AS "winnerSide",
                   s.annulled                                 AS "annulled",
                   s.status                                   AS "status",
                   s.bet                                      AS "bet",
                   s.game_type                                AS "gameType",
                   s.variant                                  AS "variant",
                   s.time_limit                               AS "timeLimit",
                   s.time_base                                AS "timeBase",
                   s.time_increment                           AS "timeIncrement",
                   s.duration_ms                              AS "durationMs",
                   coalesce(u.nickname, s.opponent_nickname)  AS "opponentNickname",
                   s.rating_delta                             AS "ratingDelta"
              FROM seat s
              LEFT JOIN users u ON u.id = s.opponent_id
             ORDER BY s.played_at, s.game_id, s.round_number
        """,
    )
    fun findRoundRows(
        @Param("userId") userId: Long,
        @Param("statuses") statuses: Collection<String>,
    ): List<ProfileStatsRoundRow>

    /** [findRoundRows] with its enums read. */
    fun findSeats(
        userId: Long,
        statuses: List<GameStatus>,
    ): List<ProfileStatsSeat> =
        findRoundRows(userId, statuses.map { it.name }).map { row ->
            ProfileStatsSeat(
                gameId = row.gameId,
                roundNumber = row.roundNumber,
                playedAt = Date(row.playedAt),
                side = GameSide.valueOf(row.side),
                winnerSide = row.winnerSide?.let(GameSide::valueOf),
                annulled = row.annulled,
                status = GameStatus.valueOf(row.status),
                bet = row.bet,
                type = GameType.valueOf(row.gameType),
                variant = GameVariant.valueOf(row.variant),
                timeLimit = GameTimeLimit.valueOf(row.timeLimit),
                timeBase = row.timeBase,
                timeIncrement = row.timeIncrement,
                durationMs = row.durationMs,
                opponentNickname = row.opponentNickname,
                ratingDelta = row.ratingDelta,
            )
        }
}
