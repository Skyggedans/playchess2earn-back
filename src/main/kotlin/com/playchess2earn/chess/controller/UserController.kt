package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.UserAvatarDto
import com.playchess2earn.chess.dto.UserChangePasswordDto
import com.playchess2earn.chess.dto.UserDto
import com.playchess2earn.chess.dto.UserUpdateDto
import com.playchess2earn.chess.service.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile

@RestController
@RequestMapping("/user")
class UserController(
    private val userService: UserService,
) {
    @PutMapping("/{nickname}")
    fun getUser(@PathVariable nickname: String): UserDto = userService.getUser(nickname)

    @GetMapping("/@me")
    fun currentUser(authentication: Authentication): UserDto = userService.getCurrentUser(authentication)

    @PutMapping("/@me")
    fun update(authentication: Authentication, @RequestBody updateDto: @Valid UserUpdateDto): UserDto =
        userService.update(authentication, updateDto)

    @DeleteMapping("/@me")
    fun delete(authentication: Authentication) {
        userService.delete(authentication)
    }

    @GetMapping("/confirm")
    fun confirmEmail(@RequestParam token: String) {
        userService.confirm(token)
    }

    @GetMapping("/password/reset")
    fun resetPassword(@RequestParam email: String) {
        userService.resetPassword(email)
    }

    @PostMapping("/password/change")
    fun changePassword(
        @RequestParam token: String, @RequestBody changePasswordDto: @Valid UserChangePasswordDto,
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