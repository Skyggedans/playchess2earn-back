package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotEmpty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserChangePasswordDto(
    @JsonProperty("password")
    val password: @NotEmpty(message = "required") String,
)