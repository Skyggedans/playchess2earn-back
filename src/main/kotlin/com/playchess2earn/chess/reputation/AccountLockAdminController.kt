package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.reputation.dto.AccountLockAdminDto
import com.playchess2earn.chess.reputation.dto.AccountLockRequestDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.Date

/**
 * An admin locks an account by hand, as a FREEZE or a BAN (EG-782). ADMIN-only
 * by its own rule in `WebSecurityConfig`, as the admin routes have no blanket
 * one.
 *
 * Answers with the lock IN FORCE, which is not always the one asked for: an
 * account already locked keeps its lock, except that a BAN is written over a
 * FREEZE ([AccountLockService.lock]). The admin reads back what now holds.
 */
@RestController
@RequestMapping("/admin/account-locks")
class AccountLockAdminController(
    private val accountLockService: AccountLockService,
    private val userRepository: UserRepository,
) {
    @PostMapping
    fun lock(
        @Valid @RequestBody request: AccountLockRequestDto,
    ): AccountLockAdminDto {
        // The validator has refused all three already; these only narrow the
        // types for a caller that skips it.
        val nickname = request.nickname ?: throw ApiException(HttpStatus.BAD_REQUEST, "A nickname is required")
        val kind = request.kind ?: throw ApiException(HttpStatus.BAD_REQUEST, "A lock kind is required")
        val reason = request.reason ?: throw ApiException(HttpStatus.BAD_REQUEST, "A reason is required")

        val user =
            userRepository.findByNickname(nickname)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No user '$nickname'")

        val lock =
            accountLockService.lock(
                userId = user.id!!,
                reason = reason,
                caseId = null,
                until = request.lockedUntil?.let { Date(it) },
                kind = kind,
            ) ?: throw ApiException(HttpStatus.NOT_FOUND, "No user '$nickname'")

        return AccountLockAdminDto(
            id = lock.id!!,
            nickname = user.nickname,
            kind = lock.kind,
            reason = lock.reason,
            lockedAt = lock.lockedAt.time,
            lockedUntil = lock.lockedUntil?.time,
            caseId = lock.caseId,
        )
    }
}
