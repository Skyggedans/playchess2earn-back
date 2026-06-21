package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository


@Entity
@Table(
    name = "position_evaluations",
    indexes = [
        Index(name = "idx_position_evaluations_game_round_move", columnList = "game_id, round_number, move_number"),
    ],
)
class PositionEvaluation(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(name = "game_id", nullable = false)
    val gameId: String,

    @Column(name = "round_number", nullable = false)
    val roundNumber: Int,

    @Column(name = "move_number")
    val moveNumber: Int? = null,

    @Column(columnDefinition = "TEXT", nullable = false)
    val fen: String,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val variant: GameVariant,

    @Column(nullable = false)
    val engine: String,

    @Column(name = "engine_version")
    val engineVersion: String? = null,

    @Column
    val depth: Int? = null,

    @Column(name = "movetime_ms", nullable = false)
    val moveTimeMs: Int,

    @Column
    val cp: Int? = null,

    @Column
    val mate: Int? = null,

    @Column(name = "best_move")
    val bestMove: String? = null,
) : AbstractEntity()

interface PositionEvaluationRepository : JpaRepository<PositionEvaluation, Long> {
    /** Stored positions for a round, after each ply, ordered by ply. Excludes
     * the start position (saved with a null move number). */
    fun findByGameIdAndRoundNumberAndMoveNumberIsNotNullOrderByMoveNumberAsc(
        gameId: String,
        roundNumber: Int,
    ): List<PositionEvaluation>
}
