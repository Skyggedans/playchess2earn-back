package com.playchess2earn.chess.reputation.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.user.AccountLockKind
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size

/**
 * An admin's lock of one account (EG-782). [kind] is required: whether the
 * player keeps their wallet history and withdrawal is the decision the admin
 * is making, and no default may make it for them. Nullable in Kotlin only so a
 * missing one is the validator's 400 rather than Jackson's.
 *
 * [lockedUntil] is epoch ms; null locks for good.
 */
data class AccountLockRequestDto(
    @param:JsonProperty("nickname")
    @field:NotBlank
    val nickname: String? = null,
    @param:JsonProperty("kind")
    @field:NotNull
    val kind: AccountLockKind? = null,
    @param:JsonProperty("reason")
    @field:NotBlank
    @field:Size(max = 255)
    val reason: String? = null,
    @param:JsonProperty("lockedUntil")
    val lockedUntil: Long? = null,
)

/** The lock in force on the account once the admin's request is applied. Timestamps are epoch ms. */
data class AccountLockAdminDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("nickname")
    val nickname: String,
    @param:JsonProperty("kind")
    val kind: AccountLockKind,
    @param:JsonProperty("reason")
    val reason: String,
    @param:JsonProperty("lockedAt")
    val lockedAt: Long,
    @param:JsonProperty("lockedUntil")
    val lockedUntil: Long? = null,
    @param:JsonProperty("caseId")
    val caseId: Long? = null,
)
