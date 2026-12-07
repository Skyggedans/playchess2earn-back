package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.*
import java.util.*

@Entity
@Table(name = "users")
class User(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(unique = true)
    val email: String,
    @Column(unique = true)
    val nickname: String,
    @Column
    val password: String? = null,
    @Column
    @Enumerated(EnumType.STRING)
    val provider: AuthProvider? = null,
    @Column
    @ElementCollection(fetch = FetchType.EAGER)
    @Enumerated(EnumType.STRING)
    val roles: List<UserRole>,
    @Column
    val country: String? = null,
    // As long as UserUpdateDto accepts; the varchar(255) an unqualified String
    // gets refused every longer bio (EG-500).
    @Column(length = 5000)
    val bio: String? = null,
    @Column
    val firstName: String? = null,
    @Column
    val lastName: String? = null,
    @Column
    val fide: String? = null,
    @Column
    val uscf: String? = null,
    @Column
    val ecf: String? = null,
    @Column
    val twitch: String? = null,
    @Column
    val youtube: String? = null,
    @Column
    val x: String? = null,
    @Column
    val discord: String? = null,
    /** Verified lichess.org handle (proven via OAuth in onboarding); profile badge. */
    @Column
    val lichess: String? = null,
    /** Verified chess.com handle (proven via profile-code challenge); profile badge. */
    @Column
    val chessdotcom: String? = null,
    /**
     * FIDE-style playing title — GM, IM, FM, WGM and so on.
     *
     * Not self-declared: it is copied from a linked lichess or chess.com
     * account, and only once that link has been *proven* (OAuth, or the
     * profile-code challenge). Both sites publish the title in the same
     * response the verified ratings come from, so it carries exactly the
     * evidence the rating beside it already does.
     *
     * Stored here rather than read from `linked_chess_accounts` on demand so
     * that every surface that already has a `User` — the leaderboard, the
     * standings row — can show it without reaching into `onboarding`.
     */
    @Column
    val title: String? = null,
    /**
     * The Kickstarter backer badge this account wears (EG-877) — its label and
     * the client's icon key — or null. Written by the `kickstarter` module
     * through [UserRepository.updateBackerBadge] when a pledge is linked,
     * re-imported or its tier's badge renamed, and stored here so every surface
     * that already maps a `User` (lobby rows, realtime frames, the players
     * list, a game's seats) shows it without a lookup per row.
     */
    @Column(name = "backer_badge_label", length = 60)
    val backerBadgeLabel: String? = null,
    @Column(name = "backer_badge_icon", length = 32)
    val backerBadgeIcon: String? = null,
    /**
     * Whether the account is OPEN. False means closed -- `delete()` is a soft
     * delete and flips this.
     *
     * This used to mean two things at once (open AND e-mail-verified), which is
     * why verification could not be enforced: switching
     * `UserPrincipal.isEnabled()` on would have offered a closed account a
     * "confirm your e-mail" path back to life. Verification now lives in
     * [emailConfirmedAt].
     */
    @Column
    val enabled: Boolean = false,
    /**
     * When the e-mail was proven, or null if it never was. The sign-in path
     * refuses a null here.
     *
     * Null for a fresh local sign-up; set by `confirm()`. Set at creation for
     * providers that have already proven the address themselves (Google), since
     * there is no inbox of ours to confirm.
     */
    @Column
    val emailConfirmedAt: Date? = null,
    // text: Google's picture URL arrives as it is and can run past a thousand
    // characters; at varchar(255) that sign-up could never succeed (EG-500).
    @Column(columnDefinition = "text")
    val avatarUrl: String? = null,
    @Column
    val rating: Int = 1500,
    /** Public 0–100 trust score; starts at 80. See the `reputation` module. */
    @Column
    val reputation: Int = 80,
    /** Null until the player finishes (or skips) the post-signup onboarding wizard; the router gates on it. */
    @Column
    val onboardingCompletedAt: Date? = null,
) : AbstractEntity()

/** Whether this is an account the platform runs for itself — see [UserRole.SERVICE]. */
val User.isService: Boolean
    get() = UserRole.SERVICE in roles

/** The prefix every bot's nickname has (EG-882), and no new human's may. */
const val BOT_NICKNAME_PREFIX = "bot_"

/** Whether [nickname] starts with [BOT_NICKNAME_PREFIX], whatever the case. */
fun isBotNickname(nickname: String): Boolean = nickname.startsWith(BOT_NICKNAME_PREFIX, ignoreCase = true)

/** Whether this is one of the platform's computer opponents — see [UserRole.BOT]. */
val User.isBot: Boolean
    get() = UserRole.BOT in roles

fun User.copy(
    email: String = this.email,
    nickname: String = this.nickname,
    password: String? = this.password,
    provider: AuthProvider? = this.provider,
    roles: List<UserRole> = this.roles,
    country: String? = this.country,
    bio: String? = this.bio,
    firstName: String? = this.firstName,
    lastName: String? = this.lastName,
    fide: String? = this.fide,
    uscf: String? = this.uscf,
    ecf: String? = this.ecf,
    twitch: String? = this.twitch,
    youtube: String? = this.youtube,
    x: String? = this.x,
    discord: String? = this.discord,
    lichess: String? = this.lichess,
    chessdotcom: String? = this.chessdotcom,
    title: String? = this.title,
    backerBadgeLabel: String? = this.backerBadgeLabel,
    backerBadgeIcon: String? = this.backerBadgeIcon,
    enabled: Boolean = this.enabled,
    emailConfirmedAt: Date? = this.emailConfirmedAt,
    avatarUrl: String? = this.avatarUrl,
    rating: Int = this.rating,
    reputation: Int = this.reputation,
    onboardingCompletedAt: Date? = this.onboardingCompletedAt,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): User =
    User(
        id = this.id,
        email = email,
        nickname = nickname,
        password = password,
        provider = provider,
        roles = roles,
        country = country,
        bio = bio,
        firstName = firstName,
        lastName = lastName,
        fide = fide,
        uscf = uscf,
        ecf = ecf,
        twitch = twitch,
        youtube = youtube,
        x = x,
        discord = discord,
        lichess = lichess,
        chessdotcom = chessdotcom,
        title = title,
        backerBadgeLabel = backerBadgeLabel,
        backerBadgeIcon = backerBadgeIcon,
        enabled = enabled,
        emailConfirmedAt = emailConfirmedAt,
        avatarUrl = avatarUrl,
        rating = rating,
        reputation = reputation,
        onboardingCompletedAt = onboardingCompletedAt,
    ).apply {
        this.createdAt = createdAt
        this.updatedAt = updatedAt
    }
