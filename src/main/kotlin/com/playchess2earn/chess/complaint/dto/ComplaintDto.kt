package com.playchess2earn.chess.complaint.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.complaint.ComplaintStatus
import java.util.*


@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintDto(
    @param:JsonProperty("id")
    val id: Long,

    @param:JsonProperty("gameId")
    val gameId: String,

    @param:JsonProperty("nickname")
    val nickname: String,

    @param:JsonProperty("reason")
    val reason: String,

    @param:JsonProperty("status")
    val status: ComplaintStatus,

    @param:JsonProperty("createdBy")
    val createdBy: String,

    @param:JsonProperty("createdAt")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val createdAt: Date,

    @param:JsonProperty("updatedAt")
    @param:JsonFormat(shape = JsonFormat.Shape.STRING)
    val updatedAt: Date? = null,

    @param:JsonProperty("active")
    val active: Boolean? = null,
)