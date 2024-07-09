package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Size

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserCreateDto(
    @JsonProperty("email")
    val email: @Email(message = "notEmail") @NotEmpty(message = "required") String,

    @JsonProperty("nickname")
    val nickname: @NotEmpty(message = "required") @Size(min = 2, max = 16, message = "length") String,

    @JsonProperty("password")
    val password: @NotEmpty(message = "required") @Size(min = 5, message = "length") String,
)