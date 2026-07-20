package com.playchess2earn.chess.referral

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.*
import java.util.*


/**
 * A user's personal invite code and their leaderboard privacy choice.
 *
 * The code lives here rather than on `users` deliberately: `User` carries a
 * hand-written `copy()` extension that silently drops any field missing from
 * it, so every new column there is a standing trap. It is derived from the
 * nickname once at issue and then frozen — nicknames are mutable, and a code
 * that changed under an already-shared link would break every invite.
 */
@Entity
@Table(
    name = "referral_codes",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_referral_codes_user", columnNames = ["user_id"]),
        UniqueConstraint(name = "uq_referral_codes_code", columnNames = ["code"]),
    ],
)
class ReferralCode(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column(nullable = false)
    val code: String,

    @Column(name = "leaderboard_privacy", nullable = false)
    @Enumerated(EnumType.STRING)
    val leaderboardPrivacy: LeaderboardPrivacy = LeaderboardPrivacy.HIDDEN,
) : AbstractEntity()

fun ReferralCode.copy(
    user: User = this.user,
    code: String = this.code,
    leaderboardPrivacy: LeaderboardPrivacy = this.leaderboardPrivacy,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): ReferralCode = ReferralCode(
    id = this.id,
    user = user,
    code = code,
    leaderboardPrivacy = leaderboardPrivacy,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
