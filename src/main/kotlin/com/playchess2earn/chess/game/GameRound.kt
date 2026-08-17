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
) : AbstractEntity()

data class GameRoundId(
    val gameId: String = "",
    val number: Int = 0,
) : Serializable

interface GameRoundRepository : JpaRepository<GameRound, GameRoundId> {
    fun findAllByGameIdOrderByNumberAsc(gameId: String): List<GameRound>

    fun findByGameIdAndNumber(
        gameId: String,
        number: Int,
    ): GameRound?
}
