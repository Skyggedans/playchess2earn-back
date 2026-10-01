package com.playchess2earn.chess.maintenance.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.Size
import java.time.Instant


@JsonInclude(JsonInclude.Include.NON_NULL)
data class OpenMaintenanceRequest(
    /** ISO-8601 instant the platform expects to be back. Null promises nothing. */
    @param:JsonProperty("endsAt")
    val endsAt: Instant? = null,
    /** As long as its column; a longer one failed the save and the wall never went up (EG-500). */
    @param:JsonProperty("note")
    @field:Size(max = 500, message = "length")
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
