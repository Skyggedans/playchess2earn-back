package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size
import com.playchess2earn.chess.shared.validation.StrongPassword


@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserCreateDto(
    @param:JsonProperty("email")
    @field:Email(message = "notEmail")
    @field:NotEmpty(message = "required")
    val email: String,

    @param:JsonProperty("nickname")
    @field:NotEmpty(message = "required")
    @field:Size(min = 2, max = 16, message = "length")
    val nickname: String,

    @param:JsonProperty("password")
    @field:NotEmpty(message = "required")
    @field:StrongPassword
    val password: String,
)