package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class LoginDto(
    @param:JsonProperty("username")
    val username: String,

    @param:JsonProperty("password")
    val password: String,
)