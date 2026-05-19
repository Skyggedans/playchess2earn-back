package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotEmpty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserChangePasswordDto(
    @param:JsonProperty("password")
    val password: @NotEmpty(message = "required") String,
)