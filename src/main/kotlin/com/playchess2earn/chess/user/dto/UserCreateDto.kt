package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import com.playchess2earn.chess.shared.validation.StrongPassword


@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserCreateDto(
    @param:JsonProperty("email")
    @field:Email(message = "notEmail")
    @field:NotEmpty(message = "required")
    // RFC 5321's limit, which nothing longer can be delivered under; @Email
    // alone lets 320 through, and past 255 the sign-up failed with a 409
    // (EG-500).
    @field:Size(max = 254, message = "length")
    val email: String,

    @param:JsonProperty("nickname")
    @field:NotEmpty(message = "required")
    @field:Size(min = 2, max = 16, message = "length")
    // The bots' prefix (EG-882), in any case.
    @field:Pattern(regexp = "^(?i)(?!bot_).*$", message = "reserved")
    val nickname: String,

    @param:JsonProperty("password")
    @field:NotEmpty(message = "required")
    @field:StrongPassword
    val password: String,
)