package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


/**
 * The caller's OWN standing account lock. Timestamps are epoch ms;
 * [lockedUntil] null = permanent, liftable only by a successful appeal.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AccountLockDto(
    @param:JsonProperty("reason")
    val reason: String,

    @param:JsonProperty("lockedAt")
    val lockedAt: Long,

    @param:JsonProperty("lockedUntil")
    val lockedUntil: Long? = null,

    /** The Tribunal case behind the lock; backs the lockout screen's verdict card. */
    @param:JsonProperty("caseId")
    val caseId: Long? = null,
)
