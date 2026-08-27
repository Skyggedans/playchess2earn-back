package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonProperty
import java.time.Instant


/**
 * Whether an account is at the board, and when it last was.
 *
 * Present on a profile only when the account's `onlineVisibility` lets this
 * viewer see it — otherwise the whole object is null, which is the difference
 * between "offline" and "not your business". Always present on your own.
 *
 * [lastSeenAt] is null for an account that has never connected since the
 * `user_presence` table existed, and is not meaningful while [online] is true:
 * for a connected account it is when their newest session opened, not now.
 */
data class UserPresenceDto(
    @param:JsonProperty("online")
    val online: Boolean,
    @param:JsonProperty("lastSeenAt")
    val lastSeenAt: Instant? = null,
)
