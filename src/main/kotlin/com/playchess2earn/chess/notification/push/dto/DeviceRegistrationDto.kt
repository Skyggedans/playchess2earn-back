package com.playchess2earn.chess.notification.push.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.notification.push.DevicePlatform


/** Payload the client sends to register one device/browser for push. */
data class DeviceRegistrationDto(
    @param:JsonProperty("token")
    val token: String,

    @param:JsonProperty("platform")
    val platform: DevicePlatform,
)
