package com.playchess2earn.chess.chat.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Size

/** A report filed against one message. */
data class ChatReportCreateDto(
    @param:JsonProperty("messageId")
    val messageId: String,
    /** Optional: what the reporter wants the panel to notice — as long as a chat message may be (EG-500). */
    @param:JsonProperty("reason")
    @field:Size(max = 500, message = "length")
    val reason: String? = null,
)
