package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.UserRoleChangeDto
import com.playchess2earn.chess.user.dto.UserRolesDto
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * An admin grants and revokes ADMIN and MODERATOR, and reads who did what
 * (EG-827). ADMIN only, by the wildcard `/admin/users` rule in
 * `WebSecurityConfig` — `/admin` has no blanket rule. The rules themselves
 * are [UserRoleService]'s; `docs/admin-roles.md` lists them.
 *
 * Grant and revoke are PUT and DELETE on the role as a resource, so both are
 * idempotent and answer with the roles the account now holds.
 */
@RestController
@RequestMapping("/admin/users")
class UserRoleAdminController(
    private val roleService: UserRoleService,
    private val userService: UserService,
) {
    /** Accounts whose nickname starts with [nickname], with their roles. */
    @GetMapping
    fun find(
        @RequestParam(defaultValue = "") nickname: String,
        @RequestParam(defaultValue = "false") backer: Boolean,
    ): List<UserRolesDto> = if (backer) roleService.findBackers(nickname) else roleService.find(nickname)

    @GetMapping("/role-changes")
    fun changes(
        @RequestParam(defaultValue = "50") limit: Int,
    ): List<UserRoleChangeDto> = roleService.changes(limit)

    @GetMapping("/{userId}/roles")
    fun roles(
        @PathVariable userId: Long,
    ): UserRolesDto = roleService.rolesOf(userId)

    @PutMapping("/{userId}/roles/{role}")
    fun grant(
        authentication: Authentication,
        @PathVariable userId: Long,
        @PathVariable role: String,
    ): UserRolesDto = roleService.grant(userService.getAuthenticatedUser(authentication).id!!, userId, role)

    @DeleteMapping("/{userId}/roles/{role}")
    fun revoke(
        authentication: Authentication,
        @PathVariable userId: Long,
        @PathVariable role: String,
    ): UserRolesDto = roleService.revoke(userService.getAuthenticatedUser(authentication).id!!, userId, role)
}
