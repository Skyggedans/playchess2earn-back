package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.rating.Glicko2
import com.playchess2earn.chess.rating.Glicko2Rating
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Instant
import java.util.Date

/**
 * A user's Glicko-2 standing at solving puzzles.
 *
 * Deliberately its own table rather than a category in `user_ratings`:
 * `RatingService.refreshHeadline` sets `User.rating` from whichever category has
 * the most games, so a puzzle ladder living there would overwrite the player's
 * headline chess rating and leak into the players leaderboard's sort, filters
 * and category aggregates. Only the dependency-free [Glicko2] object is shared.
 */
@Entity
@Table(
    name = "puzzle_ratings",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_puzzle_ratings_user", columnNames = ["user_id"]),
    ],
)
class PuzzleRating(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    val rating: Double = Glicko2.DEFAULT_RATING,
    @Column(nullable = false)
    val rd: Double = Glicko2.DEFAULT_RD,
    @Column(nullable = false)
    val volatility: Double = Glicko2.DEFAULT_VOLATILITY,
    @Column(name = "puzzles_count", nullable = false)
    val puzzlesCount: Int = 0,
    @Column(nullable = false)
    val peak: Double = Glicko2.DEFAULT_RATING,
    @Column(name = "last_played_at")
    val lastPlayedAt: Instant? = null,
) : AbstractEntity() {
    fun toGlicko(): Glicko2Rating = Glicko2Rating(rating, rd, volatility)
}

fun PuzzleRating.copy(
    rating: Double = this.rating,
    rd: Double = this.rd,
    volatility: Double = this.volatility,
    puzzlesCount: Int = this.puzzlesCount,
    peak: Double = this.peak,
    lastPlayedAt: Instant? = this.lastPlayedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): PuzzleRating =
    PuzzleRating(
        id = this.id,
        user = this.user,
        rating = rating,
        rd = rd,
        volatility = volatility,
        puzzlesCount = puzzlesCount,
        peak = peak,
        lastPlayedAt = lastPlayedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
