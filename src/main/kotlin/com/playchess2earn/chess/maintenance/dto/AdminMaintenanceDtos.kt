package com.playchess2earn.chess.maintenance.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.Instant


@JsonInclude(JsonInclude.Include.NON_NULL)
data class OpenMaintenanceRequest(
    /** ISO-8601 instant the platform expects to be back. Null promises nothing. */
    @param:JsonProperty("endsAt")
    val endsAt: Instant? = null,
    @param:JsonProperty("note")
    val note: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class AdminMaintenanceDto(
    @param:JsonProperty("enabled")
    val enabled: Boolean,
    @param:JsonProperty("startedAt")
    val startedAt: String? = null,
    @param:JsonProperty("endsAt")
    val endsAt: String? = null,
    @param:JsonProperty("note")
    val note: String? = null,
    /** True when the wall is held up by config rather than by a window. */
    @param:JsonProperty("forcedByConfig")
    val forcedByConfig: Boolean = false,
)
