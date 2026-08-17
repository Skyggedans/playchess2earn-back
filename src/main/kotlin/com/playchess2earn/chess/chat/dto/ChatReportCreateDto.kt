package com.playchess2earn.chess.chat.dto

import com.fasterxml.jackson.annotation.JsonProperty

/** A report filed against one message. */
data class ChatReportCreateDto(
    @param:JsonProperty("messageId")
    val messageId: String,
    /** Optional: what the reporter wants the panel to notice. */
    @param:JsonProperty("reason")
    val reason: String? = null,
)
