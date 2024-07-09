package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.ComplaintStatus
import java.util.*

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintDto(
    @JsonProperty("id")
    val id: Long,

    @JsonProperty("gameId")
    val gameId: String,

    @JsonProperty("nickname")
    val nickname: String,

    @JsonProperty("reason")
    val reason: String,

    @JsonProperty("status")
    val status: ComplaintStatus,

    @JsonProperty("createdBy")
    val createdBy: String,

    @JsonProperty("createdAt")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @JsonProperty("updatedAt")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    val updatedAt: Date? = null,

    @JsonProperty("active")
    val active: Boolean? = null,
)