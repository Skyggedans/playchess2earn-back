package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.UserRole

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserDto(
    @JsonProperty("id")
    val id: Long? = null,

    @JsonProperty("email")
    val email: String,

    @JsonProperty("nickname")
    val nickname: String,

    @JsonProperty("roles")
    val roles: List<UserRole>,

    @JsonProperty("country")
    val country: String? = null,

    @JsonProperty("bio")
    val bio: String? = null,

    @JsonProperty("firstName")
    val firstName: String? = null,

    @JsonProperty("lastName")
    val lastName: String? = null,

    @JsonProperty("fide")
    val fide: String? = null,

    @JsonProperty("uscf")
    val uscf: String? = null,

    @JsonProperty("ecf")
    val ecf: String? = null,

    @JsonProperty("enabled")
    val enabled: Boolean = false,

    @JsonProperty("avatarUrl")
    val avatarUrl: String? = null,

    @JsonProperty("rating")
    val rating: Int = 1500,
)