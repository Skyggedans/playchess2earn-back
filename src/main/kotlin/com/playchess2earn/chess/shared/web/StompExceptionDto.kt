package com.playchess2earn.chess.shared.web

import com.fasterxml.jackson.annotation.JsonTypeName


@JsonTypeName("StompExceptionDto")
data class StompExceptionDto(
    val code: String,
    val message: String?
)