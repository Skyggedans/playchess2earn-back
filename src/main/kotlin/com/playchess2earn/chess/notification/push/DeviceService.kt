package com.playchess2earn.chess.notification.push

import com.playchess2earn.chess.notification.push.dto.DeviceRegistrationDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant


@Service
class DeviceService(
    private val deviceTokenRepository: DeviceTokenRepository,
    private val userService: UserService,
) {
    /**
     * Register (or re-own/refresh) a device token for the current user. A token
     * is globally unique, so if it already exists we move it to this user and
     * bump [DeviceToken.lastSeenAt] rather than inserting a duplicate.
     */
    @Transactional
    fun register(authentication: Authentication, dto: DeviceRegistrationDto) {
        val userId = currentUserId(authentication)

        val existing = deviceTokenRepository.findByToken(dto.token)

        deviceTokenRepository.save(
            DeviceToken(
                id = existing?.id,
                userId = userId,
                token = dto.token,
                platform = dto.platform,
                lastSeenAt = Instant.now(),
            )
        )
    }

    /** Remove a token on sign-out. Idempotent — a no-op if already gone. */
    @Transactional
    fun unregister(authentication: Authentication, token: String) {
        // Only the guard is wanted: an anonymous caller is refused before the token is touched.
        val _ = currentUserId(authentication)

        deviceTokenRepository.deleteByToken(token)
    }

    private fun currentUserId(authentication: Authentication): Long =
        userService.getAuthenticatedUser(authentication).id
            ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
}
