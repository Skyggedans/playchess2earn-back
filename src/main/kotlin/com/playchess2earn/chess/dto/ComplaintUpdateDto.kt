package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.ComplaintStatus

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ComplaintUpdateDto(
    @JsonProperty("complaintId")
    val complaintId: Long,

    @JsonProperty("status")
    val status: ComplaintStatus,
)