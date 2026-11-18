package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.user.AccountLockKind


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

    /**
     * `FREEZE` or `BAN` (EG-782): whether the lockout screen offers wallet
     * history and a withdrawal. Nullable so a client that predates it, and a
     * server that predates it, both keep working.
     */
    @param:JsonProperty("kind")
    val kind: AccountLockKind? = null,
)
