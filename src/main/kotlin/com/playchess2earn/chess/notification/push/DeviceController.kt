package com.playchess2earn.chess.notification.push

import com.playchess2earn.chess.notification.push.dto.DeviceRegistrationDto
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*


/**
 * Device push-token registry for the current user. Authenticated by default
 * (only `/user/@me` itself is permit-all; sub-paths fall through to
 * `authenticated`, same as `/user/@me/settings`).
 */
@RestController
@RequestMapping("/user/@me/devices")
class DeviceController(
    private val deviceService: DeviceService,
) {
    @PostMapping
    fun register(
        authentication: Authentication,
        @RequestBody dto: @Valid DeviceRegistrationDto,
    ) = deviceService.register(authentication, dto)

    @DeleteMapping("/{token}")
    fun unregister(
        authentication: Authentication,
        @PathVariable token: String,
    ) = deviceService.unregister(authentication, token)
}
