package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.io.Serializable


enum class GameAnalysisStatus { PENDING, READY, FAILED }

/** Composite key — one analysis per (game, round). */
data class GameAnalysisId(
    val gameId: String = "",
    val roundNumber: Int = 0,
) : Serializable

/**
 * The cached post-game analysis for one round. One row per (game, round); the
 * per-move detail is kept as a JSON blob since it's only ever read whole, while
 * the per-player summary lives in columns for cheap querying later.
 */
@Entity
@Table(name = "game_analyses")
@IdClass(GameAnalysisId::class)
class GameAnalysis(
    @Id
    @Column(name = "game_id")
    val gameId: String,

    @Id
    @Column(name = "round_number")
    val roundNumber: Int,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    var status: GameAnalysisStatus,

    @Column
    var engine: String? = null,

    @Column
    var depth: Int? = null,

    @Column(name = "move_time_ms")
    var moveTimeMs: Int? = null,

    @Column(name = "moves_json", columnDefinition = "TEXT")
    var movesJson: String? = null,

    @Column(name = "white_accuracy")
    var whiteAccuracy: Double? = null,

    @Column(name = "white_acpl")
    var whiteAcpl: Int? = null,

    @Column(name = "white_inaccuracies")
    var whiteInaccuracies: Int? = null,

    @Column(name = "white_mistakes")
    var whiteMistakes: Int? = null,

    @Column(name = "white_blunders")
    var whiteBlunders: Int? = null,

    @Column(name = "black_accuracy")
    var blackAccuracy: Double? = null,

    @Column(name = "black_acpl")
    var blackAcpl: Int? = null,

    @Column(name = "black_inaccuracies")
    var blackInaccuracies: Int? = null,

    @Column(name = "black_mistakes")
    var blackMistakes: Int? = null,

    @Column(name = "black_blunders")
    var blackBlunders: Int? = null,

    @Column(name = "narrative_text", columnDefinition = "TEXT")
    var narrativeText: String? = null,

    /** Language the cached narrative was generated in; regenerate on mismatch. */
    @Column(name = "narrative_lang")
    var narrativeLang: String? = null,
) : AbstractEntity()

interface GameAnalysisRepository : JpaRepository<GameAnalysis, GameAnalysisId> {
    fun findByStatus(status: GameAnalysisStatus): List<GameAnalysis>
}
