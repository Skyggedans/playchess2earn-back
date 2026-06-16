package com.playchess2earn.chess.chat.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


/** A compact snapshot of the message a reply quotes — sender handle + text. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ChatQuoteDto(
    @param:JsonProperty("who")
    val who: String?,

    @param:JsonProperty("text")
    val text: String?,
)
