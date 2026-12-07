package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName
import com.playchess2earn.chess.user.UserRole

@JsonTypeName("StompUserDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompUserDto(
    @param:JsonProperty("id")
    val id: Long,
    /**
     * Deliberately absent from every broadcast frame.
     *
     * This DTO travels on the public game, lobby and live-games topics -- all
     * `permitAll`, all anonymously subscribable -- so a populated address here
     * hands both players' e-mail to every guest watching. [UserMapper] ignores
     * the source field; the property survives only so a frame that legitimately
     * carries one (none today) has somewhere to put it, and `NON_NULL` keeps the
     * key out of the JSON entirely.
     */
    @param:JsonProperty("e")
    val email: String? = null,
    @param:JsonProperty("n")
    val nickname: String,
    @param:JsonProperty("r")
    val roles: List<UserRole>,
    @param:JsonProperty("c")
    val country: String? = null,
    @param:JsonProperty("b")
    val bio: String? = null,
    @param:JsonProperty("f")
    val firstName: String? = null,
    @param:JsonProperty("l")
    val lastName: String? = null,
    @param:JsonProperty("fi")
    val fide: String? = null,
    @param:JsonProperty("us")
    val uscf: String? = null,
    @param:JsonProperty("ec")
    val ecf: String? = null,
    @param:JsonProperty("tw")
    val twitch: String? = null,
    @param:JsonProperty("yt")
    val youtube: String? = null,
    @param:JsonProperty("xh")
    val x: String? = null,
    @param:JsonProperty("dc")
    val discord: String? = null,
    @param:JsonProperty("li")
    val lichess: String? = null,
    @param:JsonProperty("cd")
    val chessdotcom: String? = null,
    @param:JsonProperty("en")
    val enabled: Boolean,
    @param:JsonProperty("a")
    val avatarUrl: String? = null,
    @param:JsonProperty("ra")
    val rating: Int = 1500,
    /** Public 0-100 trust score; mirrors [UserDto.reputation]. `ra` is taken by the rating. */
    @param:JsonProperty("rp")
    val reputation: Int = 80,
    /**
     * GM/IM/FM…, mirroring [UserDto.title].
     *
     * Public, like the rating beside it: it rests on the same proven link to a
     * lichess or chess.com account, so anywhere the rating is safe to show, so
     * is this.
     */
    @param:JsonProperty("ti")
    val title: String? = null,
    /** The Kickstarter backer badge's label and icon key (EG-877). */
    @param:JsonProperty("bb")
    val backerBadgeLabel: String? = null,
    @param:JsonProperty("bi")
    val backerBadgeIcon: String? = null,
    /**
     * True for one of the platform's bots (EG-882), so a seat, a lobby row or
     * a live board can say so. Null — and absent from the frame — for
     * everybody else, as [backerBadgeLabel] is for a player without a badge.
     */
    @param:JsonProperty("bt")
    val isBot: Boolean? = null,
    /**
     * When this account was last at the board, epoch millis.
     *
     * Flattened rather than nested the way [UserDto.presence] is, because the
     * STOMP shape trades structure for bytes everywhere else too. Null while the
     * account is connected -- the server stamps on connect as well as on
     * disconnect, so for a live session the stamp is when it opened, and "last
     * seen 20 minutes ago" under a green dot reads as a contradiction.
     */
    @param:JsonProperty("ls")
    val lastSeenAt: Long? = null,
)
