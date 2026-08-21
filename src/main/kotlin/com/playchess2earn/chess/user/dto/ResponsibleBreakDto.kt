package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


/**
 * The caller's OWN standing responsible-gaming pause, on exactly the terms
 * [AccountLockDto] sets: filled in by `getCurrentUser` only, so nobody reading
 * someone else's profile learns they took a break. Timestamps are epoch ms.
 *
 * Rides on `/user/@me` so the client knows the money side is closed without a
 * second request — the same reason the lock does.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ResponsibleBreakDto(
    /** `TIMEOUT` or `SELF_EXCLUSION`. */
    @param:JsonProperty("kind")
    val kind: String,

    @param:JsonProperty("startedAt")
    val startedAt: Long,

    /** Null = permanent. Only a self-exclusion may be permanent. */
    @param:JsonProperty("endsAt")
    val endsAt: Long? = null,

    /** When a requested reopening takes effect; null = none asked for. */
    @param:JsonProperty("reopenEffectiveAt")
    val reopenEffectiveAt: Long? = null,
)
