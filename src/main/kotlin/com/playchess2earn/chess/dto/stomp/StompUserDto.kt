package com.playchess2earn.chess.dto.stomp

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.UserRole

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompUserDto(
    @JsonProperty("id")
    val id: Long,

    @JsonProperty("e")
    val email: String,

    @JsonProperty("n")
    val nickname: String,

    @JsonProperty("r")
    val roles: List<UserRole>,

    @JsonProperty("c")
    val country: String? = null,

    @JsonProperty("b")
    val bio: String? = null,

    @JsonProperty("f")
    val firstName: String? = null,

    @JsonProperty("l")
    val lastName: String? = null,

    @JsonProperty("fi")
    val fide: String? = null,

    @JsonProperty("us")
    val uscf: String? = null,

    @JsonProperty("ec")
    val ecf: String? = null,

    @JsonProperty("en")
    val enabled: Boolean,

    @JsonProperty("a")
    val avatarUrl: String? = null,

    @JsonProperty("ra")
    val rating: Int = 1500,
)