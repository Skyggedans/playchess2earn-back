package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.Date

enum class LinkedPlatform {
    LICHESS,
    CHESSDOTCOM,
}

enum class LinkStatus {
    PENDING,
    VERIFIED,
}

/**
 * A link between an app account and an external chess site. PENDING while
 * ownership is being proven; VERIFIED once proven, at which point the per-speed
 * rating snapshot is frozen for the profile badge and the one-time rating seed.
 * `userId` is a scalar (no `@ManyToOne User`) — no lazy join needed and it keeps
 * this module free of the `user` entity graph.
 */
@Entity
@Table(
    name = "linked_chess_accounts",
    uniqueConstraints = [
        UniqueConstraint(columnNames = ["user_id", "platform"]),
    ],
)
class LinkedChessAccount(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(name = "user_id", nullable = false)
    val userId: Long,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val platform: LinkedPlatform,
    @Column(name = "external_username", nullable = false)
    val externalUsername: String,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val status: LinkStatus,
    @Column(name = "verified_at")
    val verifiedAt: Date? = null,
    /** The playing title the site publishes — GM, IM, FM, WGM … */
    @Column
    val title: String? = null,
    @Column(name = "rating_bullet")
    val ratingBullet: Int? = null,
    @Column(name = "rating_blitz")
    val ratingBlitz: Int? = null,
    @Column(name = "rating_rapid")
    val ratingRapid: Int? = null,
    @Column(name = "rating_classical")
    val ratingClassical: Int? = null,
    @Column(name = "games_bullet")
    val gamesBullet: Int? = null,
    @Column(name = "games_blitz")
    val gamesBlitz: Int? = null,
    @Column(name = "games_rapid")
    val gamesRapid: Int? = null,
    @Column(name = "games_classical")
    val gamesClassical: Int? = null,
    @Column(name = "challenge_token")
    val challengeToken: String? = null,
    @Column(name = "challenge_issued_at")
    val challengeIssuedAt: Date? = null,
) : AbstractEntity()

fun LinkedChessAccount.copy(
    status: LinkStatus = this.status,
    externalUsername: String = this.externalUsername,
    verifiedAt: Date? = this.verifiedAt,
    title: String? = this.title,
    ratingBullet: Int? = this.ratingBullet,
    ratingBlitz: Int? = this.ratingBlitz,
    ratingRapid: Int? = this.ratingRapid,
    ratingClassical: Int? = this.ratingClassical,
    gamesBullet: Int? = this.gamesBullet,
    gamesBlitz: Int? = this.gamesBlitz,
    gamesRapid: Int? = this.gamesRapid,
    gamesClassical: Int? = this.gamesClassical,
    challengeToken: String? = this.challengeToken,
    challengeIssuedAt: Date? = this.challengeIssuedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): LinkedChessAccount =
    LinkedChessAccount(
        id = this.id,
        userId = this.userId,
        platform = this.platform,
        externalUsername = externalUsername,
        status = status,
        verifiedAt = verifiedAt,
        title = title,
        ratingBullet = ratingBullet,
        ratingBlitz = ratingBlitz,
        ratingRapid = ratingRapid,
        ratingClassical = ratingClassical,
        gamesBullet = gamesBullet,
        gamesBlitz = gamesBlitz,
        gamesRapid = gamesRapid,
        gamesClassical = gamesClassical,
        challengeToken = challengeToken,
        challengeIssuedAt = challengeIssuedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
