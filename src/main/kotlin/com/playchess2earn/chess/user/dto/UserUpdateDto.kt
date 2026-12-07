package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size


/**
 * The profile form. A field with no limit of its own is held to its column's
 * width, 255: past it the save failed with 409 "That value is already taken"
 * (EG-500).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserUpdateDto(
    @param:JsonProperty("nickname")
    @field:Size(min = 2, max = 16, message = "length")
    // The bots' prefix (EG-882), in any case.
    @field:Pattern(regexp = "^(?i)(?!bot_).*$", message = "reserved")
    val nickname: String? = null,

    @param:JsonProperty("country")
    @field:Size(max = 255, message = "length")
    val country: String? = null,

    @param:JsonProperty("bio")
    @field:Size(max = 5000, message = "length")
    val bio: String? = null,

    @param:JsonProperty("firstName")
    @field:Size(max = 255, message = "length")
    val firstName: String? = null,

    @param:JsonProperty("lastName")
    @field:Size(max = 255, message = "length")
    val lastName: String? = null,
)