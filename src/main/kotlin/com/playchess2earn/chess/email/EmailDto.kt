package com.playchess2earn.chess.email

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty


@JsonInclude(JsonInclude.Include.NON_NULL)
data class EmailDto(
    @param:JsonProperty("recipient")
    val recipient: String,

    @param:JsonProperty("subject")
    val subject: String,

    @param:JsonProperty("url")
    val url: String? = null,

    @param:JsonProperty("templateName")
    val templateName: String? = null,
)
