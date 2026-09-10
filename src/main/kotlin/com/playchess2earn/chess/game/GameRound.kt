package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.io.Serializable
import java.time.Instant

/**
 * Immutable identity and persisted final/current state of one board played
 * within a match. A rematch creates a new row instead of overwriting history.
 */
@Entity
@Table(name = "game_rounds")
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
    @Column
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
) : AbstractEntity()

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
}
