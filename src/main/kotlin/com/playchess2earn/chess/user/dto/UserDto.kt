package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.reputation.ReputationBand
import com.playchess2earn.chess.user.UserRole
import java.util.Date

@JsonTypeName("UserDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserDto(
    @param:JsonProperty("id")
    val id: Long? = null,
    /**
     * The caller's OWN address, on the same terms as [lock], [mute] and
     * [responsibleBreak]: filled in by the `/user/@me` paths only.
     *
     * It used to be non-null and mapped by name, which meant every `UserDto` of
     * *another* player carried it -- and `LobbyGameDto` nests three of them on
     * `GET /lobby`, which is `permitAll`. An anonymous request for the open
     * boards answered with the players' e-mail addresses.
     *
     * Nobody reads it off this DTO; e-mail is sent from the `User` entity. So it
     * is left unset by the mapper and `@JsonInclude(NON_NULL)` omits the key
     * entirely for everyone the caller is not.
     */
    @param:JsonProperty("email")
    val email: String? = null,
    @param:JsonProperty("nickname")
    val nickname: String,
    @param:JsonProperty("roles")
    val roles: List<UserRole>,
    @param:JsonProperty("country")
    val country: String? = null,
    @param:JsonProperty("bio")
    val bio: String? = null,
    @param:JsonProperty("firstName")
    val firstName: String? = null,
    @param:JsonProperty("lastName")
    val lastName: String? = null,
    @param:JsonProperty("fide")
    val fide: String? = null,
    @param:JsonProperty("uscf")
    val uscf: String? = null,
    @param:JsonProperty("ecf")
    val ecf: String? = null,
    @param:JsonProperty("twitch")
    val twitch: String? = null,
    @param:JsonProperty("youtube")
    val youtube: String? = null,
    @param:JsonProperty("x")
    val x: String? = null,
    @param:JsonProperty("discord")
    val discord: String? = null,
    @param:JsonProperty("lichess")
    val lichess: String? = null,
    @param:JsonProperty("chessdotcom")
    val chessdotcom: String? = null,
    @param:JsonProperty("enabled")
    val enabled: Boolean = false,
    @param:JsonProperty("avatarUrl")
    val avatarUrl: String? = null,
    @param:JsonProperty("rating")
    val rating: Int = 1500,
    /** Public 0–100 trust score; starts at 80. Mapped straight from the users row. */
    @param:JsonProperty("reputation")
    val reputation: Int = 80,
    @param:JsonProperty("createdAt")
    val createdAt: Date? = null,
    /** Null until the user finishes/skips onboarding; the client's router gates the wizard on it. */
    @param:JsonProperty("onboardingCompletedAt")
    val onboardingCompletedAt: Date? = null,
    /** Total engaged play time across finished games, in milliseconds. */
    @param:JsonProperty("timePlayedMs")
    val timePlayedMs: Long = 0,
    /** Games that reached a real conclusion. */
    @param:JsonProperty("gamesCompleted")
    val gamesCompleted: Int = 0,
    /** Games that had an opponent and ended (concluded or aborted); the completion denominator. */
    @param:JsonProperty("gamesStarted")
    val gamesStarted: Int = 0,
    /**
     * Who may challenge this user (their privacy setting); gates the Challenge
     * button. Nullable so the MapStruct `User -> UserDto` mapping can leave it
     * unset (getUser fills it in explicitly); the client treats null as EVERYONE.
     */
    @param:JsonProperty("challengePolicy")
    val challengePolicy: AudiencePolicy? = null,
    /**
     * The caller's OWN standing account lock. Filled in by
     * [com.playchess2earn.chess.user.UserService.getCurrentUser] ONLY — a
     * visitor reading someone else's profile via `getUser` never receives it,
     * so a locked player's public profile renders exactly like anyone else's.
     *
     * Nullable on purpose, twice over: the lock lives in its own table, so the
     * MapStruct `User -> UserDto` mapping has no source and must be allowed to
     * leave it unset (a non-null Kotlin DTO field with no source NPEs inside
     * MapStruct and surfaces as a mystery 401 — the `challengePolicy`
     * precedent above); and `@JsonInclude(NON_NULL)` then omits the key
     * entirely for the ~all users who are not locked.
     */
    @param:JsonProperty("lock")
    val lock: AccountLockDto? = null,
    /**
     * The caller's OWN standing chat mute, on exactly the same terms as [lock]:
     * `getCurrentUser` only, nullable so MapStruct may leave it unset, omitted
     * from the payload entirely for everybody who is not muted.
     */
    @param:JsonProperty("mute")
    val mute: ChatMuteDto? = null,
    /**
     * The caller's OWN standing responsible-gaming pause, on exactly the same
     * terms as [lock]: `getCurrentUser` only, nullable so MapStruct may leave
     * it unset, omitted from the payload entirely for everybody who is not
     * paused.
     */
    @param:JsonProperty("responsibleBreak")
    val responsibleBreak: ResponsibleBreakDto? = null,
    /**
     * Tier badge derived from [rating] (GM/IM/FM/CM), or null below CM — the
     * same derivation `PlayerDto.title` already ships on the leaderboard.
     *
     * Derived, so MapStruct has no source for it and it must be nullable for
     * exactly the reason [challengePolicy] is; filled in by
     * [com.playchess2earn.chess.user.UserService]. Do NOT add a `@Mapping` for
     * it — a mapping with no source is the documented NPE-then-mystery-401.
     */
    @param:JsonProperty("title")
    val title: String? = null,
    /** The Kickstarter backer badge (EG-877): mapped from the entity by name. */
    @param:JsonProperty("backerBadgeLabel")
    val backerBadgeLabel: String? = null,
    @param:JsonProperty("backerBadgeIcon")
    val backerBadgeIcon: String? = null,
    /**
     * Whether this account is one of the platform's bots (EG-882). Mapped by
     * an expression off the roles, so MapStruct always has a source for it.
     */
    @param:JsonProperty("isBot")
    val isBot: Boolean = false,
    /**
     * Whether this account is connected, and when it last was — or null when
     * the viewer may not see that, which is not the same as being offline.
     *
     * Derived like [challengePolicy] and [title], so the same rule applies: no
     * `@Mapping` for it, nullable, filled in by
     * [com.playchess2earn.chess.user.UserService].
     */
    @param:JsonProperty("presence")
    val presence: UserPresenceDto? = null,
    /**
     * The consequence band [reputation] falls into, derived here rather than by
     * every reader.
     *
     * The client used to derive it from the score with its own copy of the
     * thresholds, because this payload never carried one — so the profile chip
     * and the Reputation tab (which reads the server's band off
     * `ReputationDto`) could disagree the day the ladder moved. `ReputationBand`
     * lives in `shared`, so saying it here costs `user` no dependency at all.
     *
     * Derived like [challengePolicy], [title] and [presence]: no `@Mapping`,
     * nullable, filled in by [com.playchess2earn.chess.user.UserService].
     */
    @param:JsonProperty("reputationBand")
    val reputationBand: ReputationBand? = null,
    /**
     * The brand this player acts for, when its page is public — what a
     * visitor's sponsor card on the profile draws (EG-756). Null, and absent
     * from the payload, for everybody else.
     *
     * Derived like [presence]: no `@Mapping`, nullable, filled in by
     * [com.playchess2earn.chess.user.UserService.getUser] only, so the players
     * nested on a lobby row never carry it.
     */
    @param:JsonProperty("sponsor")
    val sponsor: UserSponsorDto? = null,
    /**
     * The winner badges this player carries: a paid place on a brand's
     * sponsored event, for a brand they let show it (EG-763). Null, and absent
     * from the payload, for a player with none.
     *
     * Derived like [sponsor]: no `@Mapping`, nullable, filled in by
     * [com.playchess2earn.chess.user.UserService.getUser] only.
     */
    @param:JsonProperty("winnerBadges")
    val winnerBadges: List<UserWinnerBadgeDto>? = null,
)
