package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

/**
 * One tactics position from the imported bank.
 *
 * [fen] is already advanced past the puzzle's setup move: in the Lichess open
 * database the CSV `FEN` column is the position *before* the opponent plays
 * `Moves[0]`, and only what follows is the solver's problem. [setupUci] keeps
 * that move for provenance.
 *
 * [solutionUci] is the whole line, space-separated: even indices are the
 * solver's moves, odd indices the opponent's scripted replies. It is read only
 * inside [PuzzleValidator] and never reaches a DTO.
 */
@Entity
@Table(
    name = "puzzles",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_puzzles_lichess_id", columnNames = ["lichess_id"]),
    ],
)
class Puzzle(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "lichess_id", nullable = false, length = 16)
    val lichessId: String,
    @Column(nullable = false, length = 120)
    val fen: String,
    @Column(name = "setup_uci", length = 6)
    val setupUci: String? = null,
    @Column(name = "solution_uci", nullable = false, length = 255)
    val solutionUci: String,
    /** Total plies in [solutionUci], solver moves and replies together. */
    @Column(name = "ply_count", nullable = false)
    val plyCount: Int,
    @Column(nullable = false)
    val rating: Int,
    @Column(name = "rating_dev", nullable = false)
    val ratingDev: Int,
    @Column(nullable = false)
    val popularity: Int = 0,
    @Column(name = "nb_plays", nullable = false)
    val nbPlays: Int = 0,
    @Column(nullable = false, length = 512)
    val themes: String = "",
    @Column(name = "opening_tags", length = 255)
    val openingTags: String? = null,
    @Column(name = "game_url", length = 255)
    val gameUrl: String? = null,
    /**
     * A stable random in `[0, 1)` assigned at import. Selection seeks into
     * `(rating, sort_key)` instead of sorting the whole band by `random()`.
     */
    @Column(name = "sort_key", nullable = false)
    val sortKey: Double,
    @Column(nullable = false)
    val enabled: Boolean = true,
) : AbstractEntity() {
    /** The line split into plies. */
    val solution: List<String>
        get() = solutionUci.split(' ').filter { it.isNotBlank() }

    /** How many moves the solver actually has to find. */
    val solverMoveCount: Int
        get() = (plyCount + 1) / 2

    /** The first theme tag, used as the coarse label shown in free sessions. */
    val primaryTheme: String?
        get() = themes.split(' ').firstOrNull { it.isNotBlank() }
}

fun Puzzle.copy(
    enabled: Boolean = this.enabled,
    rating: Int = this.rating,
    ratingDev: Int = this.ratingDev,
    popularity: Int = this.popularity,
    nbPlays: Int = this.nbPlays,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): Puzzle =
    Puzzle(
        id = this.id,
        lichessId = this.lichessId,
        fen = this.fen,
        setupUci = this.setupUci,
        solutionUci = this.solutionUci,
        plyCount = this.plyCount,
        rating = rating,
        ratingDev = ratingDev,
        popularity = popularity,
        nbPlays = nbPlays,
        themes = this.themes,
        openingTags = this.openingTags,
        gameUrl = this.gameUrl,
        sortKey = this.sortKey,
        enabled = enabled,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
