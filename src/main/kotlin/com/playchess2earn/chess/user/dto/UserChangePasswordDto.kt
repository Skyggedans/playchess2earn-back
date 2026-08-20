package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotEmpty
import com.playchess2earn.chess.shared.validation.StrongPassword


@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserChangePasswordDto(
    @param:JsonProperty("password")
    @field:NotEmpty(message = "required")
    @field:StrongPassword
    val password: String,
)