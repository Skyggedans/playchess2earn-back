package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Index
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.io.Serializable
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * Immutable identity and persisted final/current state of one board played
 * within a match. A rematch creates a new row instead of overwriting history.
 */
@Entity
@Table(
    name = "game_rounds",
    // A player's rounds, for the read models that count them (EG-490, `RoundSeatSql`).
    indexes = [
        Index(name = "idx_game_rounds_white_player", columnList = "white_player_id"),
        Index(name = "idx_game_rounds_black_player", columnList = "black_player_id"),
    ],
)
@IdClass(GameRoundId::class)
class GameRound(
    @Id
    val gameId: String = "",
    @Id
    val number: Int,
    @ManyToOne(optional = false)
    @MapsId("gameId")
    val game: Game,
    @Column
    var fen: String? = null,
    /**
     * The position this round began from, captured when the round row is
     * created and never touched again — unlike [fen], which the first move
     * overwrites.
     *
     * Null for every round played before the column existed, and for any round
     * whose row was first written after a move had already been made. A
     * CHESS_960 round without it cannot be replayed from its moves, because the
     * shuffled back rank is not recoverable from them.
     */
    @Column(name = "start_fen")
    var startFen: String? = null,
    /** The round's whole SAN list, as on [Game.sans] — and text for the same reason (EG-500). */
    @Column(columnDefinition = "text")
    var sans: String? = null,
    @Column
    var halfMoves: Int = 0,
    @Column
    var fullMoves: Int = 0,
    @Column
    var whitePlayerTime: Int = 0,
    @Column
    var blackPlayerTime: Int = 0,
    @Column
    @Enumerated(EnumType.STRING)
    var status: GameStatus,
    @Column
    @Enumerated(EnumType.STRING)
    var currentSide: GameSide? = null,
    @Column
    @Enumerated(EnumType.STRING)
    var winnerSide: GameSide? = null,
    @Column(name = "evaluation_cp")
    var evaluationCp: Int? = null,
    @Column(name = "evaluation_mate")
    var evaluationMate: Int? = null,
    @Column(name = "evaluation_depth")
    var evaluationDepth: Int? = null,
    @Column(name = "evaluation_best_move")
    var evaluationBestMove: String? = null,
    @Column(name = "evaluation_engine")
    var evaluationEngine: String? = null,
    /** Set by the egress start webhook and used for move/video alignment. */
    @Column
    var recordingStartedAt: Instant? = null,
    @Column
    var endedAt: Instant? = null,
    /** Mirrors `Game.concludedBy` for this round — see that field for why. */
    @Column(name = "concluded_by")
    var concludedBy: String? = null,
    /** Mirrors `Game.conclusionReason` for this round — see that field for why. */
    @Column(name = "conclusion_reason")
    @Enumerated(EnumType.STRING)
    var conclusionReason: GameConclusionReason? = null,
    /**
     * What this board did to each player's rating, and where it left them.
     *
     * Per round, unlike [Game.whiteRatingDelta], which sums every round of the
     * match — the head-to-head panel lists boards, so it needs the board's own
     * numbers. Written once at settlement (`GameService.settleRating`) and never
     * touched again.
     *
     * Null for a casual round (nothing was rated) and for every round played
     * before V115 — Glicko-2 is path-dependent, so there is no honest value to
     * backfill.
     */
    @Column(name = "white_rating_delta")
    var whiteRatingDelta: Int? = null,
    @Column(name = "black_rating_delta")
    var blackRatingDelta: Int? = null,
    @Column(name = "white_rating_after")
    var whiteRatingAfter: Int? = null,
    @Column(name = "black_rating_after")
    var blackRatingAfter: Int? = null,
    /**
     * What this round settled for: the stake, the rake, whether the money
     * ledger moved, and when — the round's own copy of the `Game` columns of
     * the same names.
     *
     * `Game` holds them only while its round is current: the rematch that
     * opens the next round clears them there, so the new round's result card
     * shows nothing it has not played for. The round keeps them. Copied when
     * the round settles (`GameService.syncCurrentRound`) and never cleared.
     *
     * Null for a casual round, for a round not settled yet, and for every round
     * settled before V123 except the one each game was on then — the backfill
     * gives a record only to the round the `games` row could still vouch for.
     */
    @Column(name = "stake_amount")
    var stakeAmount: BigDecimal? = null,
    @Column(name = "rake_amount")
    var rakeAmount: BigDecimal? = null,
    @Column(name = "settled")
    var settled: Boolean? = null,
    @Column(name = "settled_at")
    var settledAt: Date? = null,
    /**
     * Who sat white and who sat black in this round (EG-501).
     *
     * Every rematch swaps the colours for the next round, so the game's seats
     * say who sits where now and nothing about a round already played. Written
     * when the row is created (`GameService.syncCurrentRound`) and never
     * changed. Read through [seats].
     *
     * Null only on a row an older build wrote during a rolling deploy; the
     * next save of the round fills it.
     */
    @Column(name = "white_player_id")
    var whitePlayerId: Long? = null,
    @Column(name = "black_player_id")
    var blackPlayerId: Long? = null,
    @Column(name = "white_player_nickname")
    var whitePlayerNickname: String? = null,
    @Column(name = "black_player_nickname")
    var blackPlayerNickname: String? = null,
    @Column(name = "annulled_by_case_id")
    var annulledByCaseId: Long? = null,
) : AbstractEntity()

/**
 * Who sat white and who sat black: in the round being played now ([Game.seats])
 * or in one already played ([GameRound.seats]). The two differ once a rematch
 * has swapped the colours (EG-501), so anything that turns a side into a player
 * asks the one for the round it is about.
 */
data class RoundSeats(
    val whitePlayerId: Long?,
    val blackPlayerId: Long?,
    val whiteNickname: String?,
    val blackNickname: String?,
) {
    fun playerIdOf(side: GameSide): Long? = if (side == GameSide.WHITE) whitePlayerId else blackPlayerId

    fun nicknameOf(side: GameSide): String? = if (side == GameSide.WHITE) whiteNickname else blackNickname
}

/** The seats of the round being played now: the lobby's players and the game's nicknames, both swapped by a rematch. */
val Game.seats: RoundSeats
    get() = RoundSeats(lobby.whitePlayer?.id, lobby.blackPlayer?.id, whitePlayerNickname, blackPlayerNickname)

/**
 * This game with its two players in each other's seats, as every rematch
 * leaves it (EG-501). What is a player's goes with them: the lobby's seat, the
 * nickname, the series score and the match's rating change so far. The clocks
 * and the side to move are the new round's to set.
 */
fun Game.withSeatsSwapped(): Game =
    copy(
        lobby = lobby.copy(whitePlayer = lobby.blackPlayer, blackPlayer = lobby.whitePlayer),
        whitePlayerNickname = blackPlayerNickname,
        blackPlayerNickname = whitePlayerNickname,
        whitePlayerScore = blackPlayerScore,
        blackPlayerScore = whitePlayerScore,
        whiteRatingDelta = blackRatingDelta,
        blackRatingDelta = whiteRatingDelta,
    )

/**
 * The seats this round was played in. A row an older build wrote without them
 * reads as the game's seats now: only a build that writes them swaps them.
 */
val GameRound.seats: RoundSeats
    get() {
        val now = game.seats

        return RoundSeats(
            whitePlayerId = whitePlayerId ?: now.whitePlayerId,
            blackPlayerId = blackPlayerId ?: now.blackPlayerId,
            whiteNickname = whitePlayerNickname ?: now.whiteNickname,
            blackNickname = blackPlayerNickname ?: now.blackNickname,
        )
    }

data class GameRoundId(
    val gameId: String = "",
    val number: Int = 0,
) : Serializable

interface GameRoundRepository : JpaRepository<GameRound, GameRoundId> {
    fun findAllByGameIdOrderByNumberAsc(gameId: String): List<GameRound>

    fun findAllByGameIdInOrderByGameIdAscNumberAsc(gameIds: Collection<String>): List<GameRound>

    fun findByGameIdAndNumber(
        gameId: String,
        number: Int,
    ): GameRound?

    fun findAllByAnnulledByCaseId(caseId: Long): List<GameRound>

    /** The latest round of [gameId] in one of [statuses] — its last result, whatever it is playing now. */
    fun findFirstByGameIdAndStatusInOrderByNumberDesc(
        gameId: String,
        statuses: Collection<GameStatus>,
    ): GameRound?

    /**
     * How many rounds in one of [statuses] [userId] sat in, from either seat —
     * the games a profile says were played (EG-490): a staked series of four
     * rounds is four games, not one. Matched on the round's own seats.
     */
    @Query(
        """
        select count(r) from GameRound r
        where r.status in :statuses
          and (r.whitePlayerId = :userId or r.blackPlayerId = :userId)
        """,
    )
    fun countRoundsOfPlayer(
        userId: Long,
        statuses: Collection<GameStatus>,
    ): Long

    /**
     * Engaged play time over the games in which [userId] has a round in one of
     * [statuses]. [Game.durationMs] already spans every round of its game, so it
     * is summed once per game, however many of its rounds match.
     */
    @Query(
        """
        select coalesce(sum(g.durationMs), 0) from Game g
        where g.id in (
            select r.gameId from GameRound r
            where r.status in :statuses
              and (r.whitePlayerId = :userId or r.blackPlayerId = :userId)
        )
        """,
    )
    fun sumPlayedMsOfPlayer(
        userId: Long,
        statuses: Collection<GameStatus>,
    ): Long
}
