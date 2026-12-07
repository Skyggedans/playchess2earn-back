package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.dto.UserRoleChangeDto
import com.playchess2earn.chess.user.dto.UserRolesDto
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * ADMIN and MODERATOR granted and revoked by an admin, with an audit row per
 * change (EG-827). Every other role stays code's: USER at sign-up, SERVICE
 * from the provisioner.
 *
 * How a change reaches the account's open sessions: it needs nothing. The JWT
 * filter loads the user row on every request (`JwtProvider.getAuthentication`)
 * and builds the authorities from the roles stored there, so the target's next
 * HTTP request already runs with the new set — a revoked admin is refused on
 * the very next call, with no sign-out and no token to wait out. The `role`
 * claim an access token carries is never read for a decision; it goes stale
 * until the next refresh and nothing minds. A STOMP socket keeps the
 * authorities of its CONNECT, but its rules only ever ask for USER, which
 * these changes never touch. The client learns of its new roles from
 * `/user/@me`, the next time it reads it.
 *
 * MODERATOR granted here skips the Tribunal's bond and eligibility
 * (`TribunalModeratorService.becomeModerator`) — it is the staff route — and
 * revoking it leaves any bond alone; the moderator retires to settle it.
 */
@Service
class UserRoleService(
    private val userRepository: UserRepository,
    private val roleChangeRepository: UserRoleChangeRepository,
) {
    @Transactional(readOnly = true)
    fun rolesOf(userId: Long): UserRolesDto = dtoOf(load(userId))

    /** Up to [MAX_MATCHES] accounts whose nickname starts with [nickname]. */
    @Transactional(readOnly = true)
    fun find(nickname: String): List<UserRolesDto> {
        val prefix = nickname.trim()

        if (prefix.isEmpty()) return emptyList()

        val escaped =
            prefix
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")

        return userRepository
            .findByNicknamePrefix(escaped, PageRequest.of(0, MAX_MATCHES))
            .map(::dtoOf)
    }

    @Transactional
    fun grant(
        actorId: Long,
        userId: Long,
        role: String,
    ): UserRolesDto = change(actorId, userId, grantable(role), UserRoleChangeAction.GRANT)

    @Transactional
    fun revoke(
        actorId: Long,
        userId: Long,
        role: String,
    ): UserRolesDto = change(actorId, userId, grantable(role), UserRoleChangeAction.REVOKE)

    /** The newest [limit] changes, clamped to 1..[MAX_CHANGES], with both nicknames. */
    @Transactional(readOnly = true)
    fun changes(limit: Int): List<UserRoleChangeDto> {
        val rows = roleChangeRepository.findNewest(PageRequest.of(0, limit.coerceIn(1, MAX_CHANGES)))
        val ids = rows.flatMap { listOf(it.actorUserId, it.targetUserId) }.toSet()
        val nicknames = userRepository.findAllById(ids).associate { it.id!! to it.nickname }

        return rows.map {
            UserRoleChangeDto(
                id = it.id!!,
                actorUserId = it.actorUserId,
                actorNickname = nicknames[it.actorUserId],
                targetUserId = it.targetUserId,
                targetNickname = nicknames[it.targetUserId],
                role = it.role,
                action = it.action,
                createdAt = it.createdAt?.time ?: 0L,
            )
        }
    }

    private fun change(
        actorId: Long,
        userId: Long,
        role: UserRole,
        action: UserRoleChangeAction,
    ): UserRolesDto {
        // The refusals that need no lock first: who is asking is not a race.
        if (action == UserRoleChangeAction.REVOKE && role == UserRole.ADMIN && actorId == userId) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.ROLE_SELF_REVOKE, "You cannot revoke your own admin role")
        }

        val user = load(userId)

        roleChangeRepository.lockRoleChanges()

        // Read again under the lock: the answer from before the wait is stale.
        val held = roleChangeRepository.rolesOf(userId).mapNotNull { name -> UserRole.entries.find { it.name == name } }

        if (action == UserRoleChangeAction.GRANT) {
            if (role in held) return dtoOf(user, held)

            // A bot (EG-882) is an account the platform runs too.
            if (UserRole.SERVICE in held || UserRole.BOT in held) {
                throw CodedApiException(
                    HttpStatus.CONFLICT,
                    ApiErrorCode.ROLE_SERVICE_ACCOUNT,
                    "A service account cannot be given a staff role",
                )
            }

            roleChangeRepository.addRole(userId, role.name)
        } else {
            if (role !in held) return dtoOf(user, held)

            if (role == UserRole.ADMIN && user.enabled && roleChangeRepository.countOpenAdmins() <= 1) {
                throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.ROLE_LAST_ADMIN, "The last admin cannot be removed")
            }

            roleChangeRepository.removeRole(userId, role.name)
        }

        val _ =
            roleChangeRepository.save(
                UserRoleChange(
                    actorUserId = actorId,
                    targetUserId = userId,
                    role = role,
                    action = action,
                ),
            )

        log.info("Role {} {} for user {} by admin {}", role, action, userId, actorId)

        return dtoOf(user, if (action == UserRoleChangeAction.GRANT) held + role else held - role)
    }

    private fun grantable(role: String): UserRole =
        GRANTABLE.find { it.name == role }
            ?: throw CodedApiException(HttpStatus.BAD_REQUEST, ApiErrorCode.ROLE_NOT_GRANTABLE, "Only ADMIN and MODERATOR can be changed here")

    private fun load(userId: Long): User =
        userRepository.findById(userId).orElse(null)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No such user")

    private fun dtoOf(
        user: User,
        roles: List<UserRole> = user.roles,
    ): UserRolesDto =
        UserRolesDto(
            userId = user.id!!,
            nickname = user.nickname,
            roles = roles.distinct().sortedBy { it.ordinal },
        )

    /**
     * Accounts wearing a Kickstarter backer badge (EG-877), the admin users
     * list's Backers filter — narrowed by a nickname prefix when one is given.
     */
    @Transactional(readOnly = true)
    fun findBackers(nickname: String): List<UserRolesDto> {
        val prefix = nickname.trim().lowercase()

        return userRepository
            .findByBackerBadgeLabelIsNotNullOrderByNicknameAsc(PageRequest.of(0, MAX_MATCHES))
            .filter { prefix.isEmpty() || it.nickname.lowercase().startsWith(prefix) }
            .map { dtoOf(it) }
    }

    private companion object {
        val GRANTABLE = listOf(UserRole.ADMIN, UserRole.MODERATOR)

        const val MAX_MATCHES = 20

        const val MAX_CHANGES = 200

        private val log = LoggerFactory.getLogger(UserRoleService::class.java)
    }
}
