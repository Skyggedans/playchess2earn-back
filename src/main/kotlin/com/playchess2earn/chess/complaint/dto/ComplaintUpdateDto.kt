package com.playchess2earn.chess.complaint.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.complaint.ComplaintStatus


@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintUpdateDto(
    @param:JsonProperty("complaintId")
    val complaintId: Long,

    @param:JsonProperty("status")
    val status: ComplaintStatus,
)