package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * One player's registration and running score inside one tournament.
 *
 * Everything the standings show is server-truth held here — the client never
 * computes a total. [streakWins] and [onFire] carry the double-point streak
 * across games: the multiplier is decided when a game finishes, not when the
 * board is rendered.
 *
 * [seedRating] is the player's Glicko-2 rating in this tournament's category,
 * snapshotted at join. It seeds the pre-start ordering and feeds the tie-break,
 * so a rating that moves mid-event cannot retroactively reshuffle the table.
 *
 * [performanceSum] is the tie-break the FAQ calls "tournament performance":
 * each finished game adds `opponentSeedRating + 1000 * (score - 0.5)`. Kept as
 * a running sum so ranking is one indexed ORDER BY rather than a per-row
 * recomputation over the pairing history.
 */
@Entity
@Table(
    name = "tournament_players",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_tournament_players", columnNames = ["tournament_id", "user_id"]),
    ],
)
class TournamentPlayer(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "tournament_id", referencedColumnName = "id", nullable = false)
    val tournament: Tournament,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val status: TournamentPlayerStatus = TournamentPlayerStatus.REGISTERED,
    @Column(name = "seed_rating", nullable = false)
    val seedRating: Int = 1500,
    @Column(nullable = false)
    val points: Int = 0,
    @Column(name = "games_played", nullable = false)
    val gamesPlayed: Int = 0,
    @Column(nullable = false)
    val wins: Int = 0,
    @Column(nullable = false)
    val draws: Int = 0,
    @Column(nullable = false)
    val losses: Int = 0,
    /** Consecutive wins so far; two of them light [onFire]. */
    @Column(name = "streak_wins", nullable = false)
    val streakWins: Int = 0,
    /** Whether the next game scores at the doubled rate. */
    @Column(name = "on_fire", nullable = false)
    val onFire: Boolean = false,
    /** Games played as white — the colour balancer picks the lower of the two. */
    @Column(name = "white_count", nullable = false)
    val whiteCount: Int = 0,
    @Column(name = "opponent_rating_sum", nullable = false)
    val opponentRatingSum: Long = 0,
    @Column(name = "performance_sum", nullable = false)
    val performanceSum: Long = 0,
    /**
     * Where this player stood immediately before their last finished game.
     *
     * Written by the result service in the same save as the award, so the page
     * can say "▲2" without keeping a client-side history it would lose on every
     * reload. Null until the player has finished a game — nothing has moved yet.
     */
    @Column(name = "previous_rank")
    val previousRank: Int? = null,
    /** Final placement, written at settlement. */
    @Column
    val place: Int? = null,
    @Column(nullable = false, precision = 19, scale = 2)
    val prize: BigDecimal = BigDecimal.ZERO,
    /** What this player actually paid to enter — the settlement input, not the current [Tournament.entryFee]. */
    @Column(name = "entry_paid", nullable = false, precision = 19, scale = 2)
    val entryPaid: BigDecimal = BigDecimal.ZERO,
    @Column(name = "joined_at", nullable = false)
    val joinedAt: Instant = Instant.now(),
    @Column(name = "left_at")
    val leftAt: Instant? = null,
    @Column(name = "paid_at")
    val paidAt: Instant? = null,
) : AbstractEntity()

fun TournamentPlayer.copy(
    status: TournamentPlayerStatus = this.status,
    seedRating: Int = this.seedRating,
    points: Int = this.points,
    gamesPlayed: Int = this.gamesPlayed,
    wins: Int = this.wins,
    draws: Int = this.draws,
    losses: Int = this.losses,
    streakWins: Int = this.streakWins,
    onFire: Boolean = this.onFire,
    whiteCount: Int = this.whiteCount,
    opponentRatingSum: Long = this.opponentRatingSum,
    performanceSum: Long = this.performanceSum,
    previousRank: Int? = this.previousRank,
    place: Int? = this.place,
    prize: BigDecimal = this.prize,
    entryPaid: BigDecimal = this.entryPaid,
    leftAt: Instant? = this.leftAt,
    paidAt: Instant? = this.paidAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): TournamentPlayer =
    TournamentPlayer(
        id = this.id,
        tournament = this.tournament,
        user = this.user,
        status = status,
        seedRating = seedRating,
        points = points,
        gamesPlayed = gamesPlayed,
        wins = wins,
        draws = draws,
        losses = losses,
        streakWins = streakWins,
        onFire = onFire,
        whiteCount = whiteCount,
        opponentRatingSum = opponentRatingSum,
        performanceSum = performanceSum,
        previousRank = previousRank,
        place = place,
        prize = prize,
        entryPaid = entryPaid,
        joinedAt = this.joinedAt,
        leftAt = leftAt,
        paidAt = paidAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
