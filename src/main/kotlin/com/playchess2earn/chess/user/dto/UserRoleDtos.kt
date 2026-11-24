package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserRoleChangeAction

/** An account and the roles it holds, as the admin roles page shows it (EG-827). */
data class UserRolesDto(
    @param:JsonProperty("userId")
    val userId: Long,
    @param:JsonProperty("nickname")
    val nickname: String,
    @param:JsonProperty("roles")
    val roles: List<UserRole>,
)

/**
 * One row of the role audit trail (EG-827). A nickname is null only for an
 * account that no longer exists; [createdAt] is epoch milliseconds.
 */
data class UserRoleChangeDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("actorUserId")
    val actorUserId: Long,
    @param:JsonProperty("actorNickname")
    val actorNickname: String?,
    @param:JsonProperty("targetUserId")
    val targetUserId: Long,
    @param:JsonProperty("targetNickname")
    val targetNickname: String?,
    @param:JsonProperty("role")
    val role: UserRole,
    @param:JsonProperty("action")
    val action: UserRoleChangeAction,
    @param:JsonProperty("createdAt")
    val createdAt: Long,
)
