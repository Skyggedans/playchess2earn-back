package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.time.Instant
import java.util.*


/**
 * A user's Glicko-2 standing in one (variant, speed) category. Created lazily on
 * the user's first rated game in that category. [peak]/[lowest] are running
 * extremes; [lastPlayedAt] drives the inactivity RD inflation.
 */
@Entity
@Table(
    name = "user_ratings",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["user_id", "variant", "speed"]),
    ],
)
class UserRating(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column
    @Enumerated(EnumType.STRING)
    val variant: GameVariant,

    @Column
    @Enumerated(EnumType.STRING)
    val speed: Speed,

    @Column
    val rating: Double = 1500.0,

    @Column
    val rd: Double = 350.0,

    @Column
    val volatility: Double = 0.06,

    @Column(name = "games_count")
    val gamesCount: Int = 0,

    @Column
    val peak: Double = 1500.0,

    @Column
    val lowest: Double = 1500.0,

    @Column(name = "last_played_at")
    val lastPlayedAt: Instant? = null,
) : AbstractEntity()

fun UserRating.copy(
    rating: Double = this.rating,
    rd: Double = this.rd,
    volatility: Double = this.volatility,
    gamesCount: Int = this.gamesCount,
    peak: Double = this.peak,
    lowest: Double = this.lowest,
    lastPlayedAt: Instant? = this.lastPlayedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): UserRating = UserRating(
    id = this.id,
    user = this.user,
    variant = this.variant,
    speed = this.speed,
    rating = rating,
    rd = rd,
    volatility = volatility,
    gamesCount = gamesCount,
    peak = peak,
    lowest = lowest,
    lastPlayedAt = lastPlayedAt,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
