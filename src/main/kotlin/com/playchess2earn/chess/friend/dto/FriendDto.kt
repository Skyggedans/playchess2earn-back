package com.playchess2earn.chess.friend.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.playchess2earn.chess.friend.FriendPresence
import com.playchess2earn.chess.shared.privacy.AudiencePolicy


/** One accepted friend, relative to the profile being viewed. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class FriendDto(
    val id: Long,
    val nickname: String,
    val rating: Int,
    val avatarUrl: String?,
    val presence: FriendPresence,
    val mutual: Boolean,
    /** FIDE-style playing title, when this friend has one. */
    val title: String? = null,
    /**
     * Whether this friend takes challenges, so the row can gate its Challenge
     * button instead of offering it and letting the server refuse.
     *
     * Not nullable: an absent policy and EVERYONE are the same answer, and the
     * rest of the app already defaults a missing settings row to EVERYONE.
     */
    val challengePolicy: AudiencePolicy = AudiencePolicy.EVERYONE,
)
