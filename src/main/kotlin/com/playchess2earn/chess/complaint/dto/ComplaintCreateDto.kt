package com.playchess2earn.chess.complaint.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintCreateDto(
    @param:JsonProperty("gameId")
    val gameId: String,

    @param:JsonProperty("reason")
    val reason: String,
)