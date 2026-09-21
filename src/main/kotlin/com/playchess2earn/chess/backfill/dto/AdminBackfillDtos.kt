package com.playchess2earn.chess.backfill.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.backfill.Change

/** One journal row; [changes] only when one run is asked for by id. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class BackfillRunDto(
    @param:JsonProperty("id")
    val id: Long,
    @param:JsonProperty("runner")
    val runner: String,
    @param:JsonProperty("mode")
    val mode: String,
    @param:JsonProperty("status")
    val status: String,
    @param:JsonProperty("startedAt")
    val startedAt: String,
    @param:JsonProperty("finishedAt")
    val finishedAt: String,
    @param:JsonProperty("examined")
    val examined: Int,
    @param:JsonProperty("changed")
    val changed: Int,
    @param:JsonProperty("buildVersion")
    val buildVersion: String? = null,
    @param:JsonProperty("error")
    val error: String? = null,
    @param:JsonProperty("changes")
    val changes: List<Change>? = null,
)

/** What a repair would do right now — a look, not a run: nothing is written and nothing is journalled. */
data class BackfillPlanDto(
    @param:JsonProperty("runner")
    val runner: String,
    @param:JsonProperty("examined")
    val examined: Int,
    @param:JsonProperty("changed")
    val changed: Int,
    @param:JsonProperty("changes")
    val changes: List<Change>,
)
