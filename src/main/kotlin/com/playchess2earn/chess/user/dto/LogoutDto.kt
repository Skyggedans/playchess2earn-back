package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonProperty

/**
 * What a sign-out may present (EG-538): the device's tokens, either or both.
 * Each one that is still good names the session it belongs to.
 */
data class LogoutDto(
    @param:JsonProperty("accessToken")
    val accessToken: String? = null,
    @param:JsonProperty("refreshToken")
    val refreshToken: String? = null,
)
