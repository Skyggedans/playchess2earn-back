package com.playchess2earn.chess.shared.web

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class EventMessageDto(
    @param:JsonProperty("message")
    val message: String,
)