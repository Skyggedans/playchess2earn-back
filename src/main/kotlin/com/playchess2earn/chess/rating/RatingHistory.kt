package com.playchess2earn.chess.rating

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*


/**
 * One immutable snapshot of a user's Glicko-2 state in a category, written after
 * each rated game. Powers the profile rating chart and accurate peak/lowest/
 * trend. `createdAt` (from [AbstractEntity]) is the point's timestamp.
 */
@Entity
@Table(
    name = "rating_history",
    indexes = [
        Index(name = "idx_rating_history_user_cat", columnList = "user_id, variant, speed, created_at"),
    ],
)
class RatingHistory(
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
    val rating: Double,

    @Column
    val rd: Double,

    @Column
    val volatility: Double,

    @Column(name = "game_id")
    val gameId: String,
) : AbstractEntity()
