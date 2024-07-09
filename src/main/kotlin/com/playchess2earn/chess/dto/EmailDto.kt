package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty

@JsonInclude(JsonInclude.Include.NON_NULL)
data class EmailDto(
    @JsonProperty("recipient")
    val recipient: String,

    @JsonProperty("subject")
    val subject: String,

    @JsonProperty("url")
    val url: String? = null,

    @JsonProperty("templateName")
    val templateName: String? = null,
)
