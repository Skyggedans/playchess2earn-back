package com.playchess2earn.chess.notification.push.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.notification.push.DevicePlatform
import jakarta.validation.constraints.Size


/** Payload the client sends to register one device/browser for push. */
data class DeviceRegistrationDto(
    /** Opaque, as long as the push provider makes it; held to the 512 V25 gave its column (EG-500). */
    @param:JsonProperty("token")
    @field:Size(max = 512, message = "length")
    val token: String,

    @param:JsonProperty("platform")
    val platform: DevicePlatform,
)
