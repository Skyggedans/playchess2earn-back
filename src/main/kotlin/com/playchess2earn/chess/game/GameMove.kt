package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.io.Serializable


/**
 * Not in the second-level cache, like [Game] (see there for the two-replica
 * reason). Moves have one more: a takeback removes move k and the next move
 * reuses the same primary key, and a per-node eternal cache went on serving
 * the taken-back move under it.
 */
@Entity
@Table(name = "moves")
@IdClass(MoveId::class)
class GameMove(
    @Id
    val gameId: String = "",

    @Id
    @Column(name = "round_number")
    val roundNumber: Int = 1,

    @Id
    val number: Int,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId("gameId")
    val game: Game,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumns(
        JoinColumn(name = "game_id", referencedColumnName = "game_id", insertable = false, updatable = false),
        JoinColumn(name = "round_number", referencedColumnName = "number", insertable = false, updatable = false),
    )
    val round: GameRound? = null,

    /** Null for a crazyhouse drop, which comes from the hand. */
    @Column
    val fromSquare: String?,

    @Column
    val toSquare: String,

    @Column
    val piece: Char,

    @Column
    val san: String? = null,

    @Column
    val uci: String,

    @Column
    @Enumerated(EnumType.STRING)
    val side: GameSide,

    @Column
    val time: Long,

    @Column
    val isDrop: Boolean? = null,

    @Column
    val whitePlayerTime: Int,

    @Column
    val blackPlayerTime: Int,

    /**
     * Offset of the move from `recordingStartedAt` of its [GameRound].
     *
     * Null when the game isn't recordable, or when the move was processed
     * before the `egress_started` webhook arrived — in that case the
     * `RecordingService.markStarted` backfill computes and writes the value
     * once the webhook lands.
     *
     * Used by the frontend replay to seek the mp4: `video.currentTime =
     * videoOffsetMs / 1000`.
     *
     * Side data, like the evaluation below: written at insert, or later by a
     * targeted update ([GameRepository.backfillVideoOffsets],
     * [GameRepository.updateMoveEvaluation]) — never through the entity.
     * `GameService.saveGame` merges the game back whole and the cascade carries
     * every move along; an updatable column let a snapshot taken before the
     * side data landed write its older value back over it (EG-457).
     */
    @Column(updatable = false)
    val videoOffsetMs: Long? = null,

    @Column(name = "evaluation_cp", updatable = false)
    val evaluationCp: Int? = null,

    @Column(name = "evaluation_mate", updatable = false)
    val evaluationMate: Int? = null,

    @Column(name = "evaluation_depth", updatable = false)
    val evaluationDepth: Int? = null,

    @Column(name = "evaluation_best_move", updatable = false)
    val evaluationBestMove: String? = null,

    @Column(name = "evaluation_engine", updatable = false)
    val evaluationEngine: String? = null,
) : AbstractEntity()

@Embeddable
private data class MoveId(
    val gameId: String,
    val roundNumber: Int,
    val number: Int
) : Serializable
