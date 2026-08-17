package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * The caller's OWN standing chat mute. Timestamps are epoch ms;
 * [mutedUntil] null = permanent, liftable only by a successful appeal.
 *
 * The client needs it to say *why* the composer is disabled. Without it a muted
 * person types, sends, and watches nothing happen — the server refuses the post
 * either way, but silence is not an explanation.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChatMuteDto(
    @param:JsonProperty("reason")
    val reason: String,
    @param:JsonProperty("mutedAt")
    val mutedAt: Long,
    @param:JsonProperty("mutedUntil")
    val mutedUntil: Long? = null,
    /** The Tribunal case behind the mute. */
    @param:JsonProperty("caseId")
    val caseId: Long? = null,
)
