package com.playchess2earn.chess.user

import com.playchess2earn.chess.user.dto.UserAvatarDto
import com.playchess2earn.chess.user.dto.UserChangePasswordDto
import com.playchess2earn.chess.user.dto.UserDto
import com.playchess2earn.chess.user.dto.UserUpdateDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile


@RestController
@RequestMapping("/user")
class UserController(
    private val userService: UserService,
    private val authRateLimiter: AuthRateLimiter,
) {
    // Public, so `authentication` is null for a signed-out visitor. It decides
    // one thing only: whether this profile's presence is visible to the caller.
    @GetMapping("/{nickname}")
    fun getUser(
        @PathVariable nickname: String,
        authentication: Authentication?,
    ): UserDto = userService.getUser(nickname, userService.viewerIdOf(authentication))

    // `/@me` is permitAll (so the `/user/{nickname}` matcher can't shadow it),
    // but it needs a real caller: Spring resolves `authentication` to null for an
    // anonymous/invalid-token request, so answer a clean 401 instead of NPEing.
    @GetMapping("/@me")
    fun currentUser(authentication: Authentication?): UserDto {
        authentication ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Authentication required")

        return userService.getCurrentUser(authentication)
    }

    @PutMapping("/@me")
    fun update(
        authentication: Authentication,
        @Valid @RequestBody updateDto: UserUpdateDto,
    ): UserDto =
        userService.update(authentication, updateDto)

    @DeleteMapping("/@me")
    fun delete(authentication: Authentication) {
        userService.delete(authentication)
    }

    @GetMapping("/confirm")
    fun confirmEmail(@RequestParam token: String) {
        userService.confirm(token)
    }

    // Both mail whatever address they are given: budgeted per mailbox and per
    // caller, or they are a mail bomb (EG-695).
    @GetMapping("/confirm/resend")
    fun resendConfirmation(
        @RequestParam email: String,
        request: HttpServletRequest,
    ) {
        authRateLimiter.checkMail(ClientIpUtil.resolve(request) ?: "unknown", email)
        userService.resendConfirmation(email)
    }

    @GetMapping("/password/reset")
    fun resetPassword(
        @RequestParam email: String,
        request: HttpServletRequest,
    ) {
        authRateLimiter.checkMail(ClientIpUtil.resolve(request) ?: "unknown", email)
        userService.resetPassword(email)
    }

    @PostMapping("/password/change")
    fun changePassword(
        @RequestParam token: String,
        @Valid @RequestBody changePasswordDto: UserChangePasswordDto,
    ) {
        userService.changePassword(token, changePasswordDto)
    }

    @GetMapping("/{nickname}/avatar")
    fun getAvatar(@PathVariable nickname: String): UserAvatarDto = userService.getAvatar(nickname)

    @GetMapping("/@me/avatar")
    fun getCurrentAvatar(authentication: Authentication): UserAvatarDto {
        return userService.getCurrentAvatar(authentication)
    }

    @PostMapping("/@me/avatar")
    fun uploadAvatar(
        authentication: Authentication, @RequestParam file: MultipartFile,
    ): UserAvatarDto = userService.uploadAvatar(authentication, file)

    @DeleteMapping("/@me/avatar")
    fun deleteAvatar(authentication: Authentication) {
        userService.deleteAvatar(authentication)
    }
}