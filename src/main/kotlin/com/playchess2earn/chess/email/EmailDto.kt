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

    /**
     * Extra Thymeleaf context variables merged into the template alongside
     * `email` and `url` (e.g. `title`, `body`, `ctaUrl` for notification emails).
     */
    @param:JsonProperty("variables")
    val variables: Map<String, Any> = emptyMap(),

    /** Extra MIME headers, such as the digest's List-Unsubscribe (EG-864). */
    @param:JsonProperty("headers")
    val headers: Map<String, String> = emptyMap(),
)
