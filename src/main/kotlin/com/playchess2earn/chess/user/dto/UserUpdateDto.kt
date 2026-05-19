package com.playchess2earn.chess.user.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Size


@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserUpdateDto(
    @param:JsonProperty("nickname")
    val nickname: @Size(min = 2, max = 16, message = "length") String? = null,

    @param:JsonProperty("country")
    val country: String? = null,

    @param:JsonProperty("bio")
    val bio: @Size(max = 5000, message = "length") String? = null,

    @param:JsonProperty("firstName")
    val firstName: String? = null,

    @param:JsonProperty("lastName")
    val lastName: String? = null,
)