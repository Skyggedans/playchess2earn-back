package com.playchess2earn.chess.complaint.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Size


@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintCreateDto(
    @param:JsonProperty("gameId")
    val gameId: String,

    /** What the dispute dialog lets a player type (EG-500). */
    @param:JsonProperty("reason")
    @field:Size(max = 500, message = "length")
    val reason: String,
)