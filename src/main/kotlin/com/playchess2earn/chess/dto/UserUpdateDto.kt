package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Size

@JsonInclude(JsonInclude.Include.NON_NULL)
data class UserUpdateDto(
    @JsonProperty("nickname")
    val nickname: @Size(min = 2, max = 16, message = "length") String? = null,

    @JsonProperty("country")
    val country: String? = null,

    @JsonProperty("bio")
    val bio: @Size(max = 5000, message = "length") String? = null,

    @JsonProperty("firstName")
    val firstName: String? = null,

    @JsonProperty("lastName")
    val lastName: String? = null,
)