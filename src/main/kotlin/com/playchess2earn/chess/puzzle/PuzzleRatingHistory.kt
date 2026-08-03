package com.playchess2earn.chess.puzzle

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

/**
 * A snapshot of a user's puzzle rating after one solved or failed puzzle, for
 * the rating graph. Append-only, so unlike the other entities it has no `copy()`.
 *
 * [sessionId] and [puzzleId] are plain scalars — a history row is a record of
 * something that happened, not a live reference, and keeping them unlinked means
 * pruning either side cannot cascade into the graph.
 */
@Entity
@Table(name = "puzzle_rating_history")
class PuzzleRatingHistory(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    val rating: Double,
    @Column(nullable = false)
    val rd: Double,
    @Column(nullable = false)
    val volatility: Double,
    @Column(name = "session_id", nullable = false, length = 16)
    val sessionId: String,
    @Column(name = "puzzle_id", nullable = false)
    val puzzleId: Long,
) : AbstractEntity()
