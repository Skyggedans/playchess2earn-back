package com.playchess2earn.chess.spectator.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName


/**
 * Everyone watching a board: how many, and which of them have names.
 *
 * The two numbers are deliberately different and both are wanted. [spectators]
 * can only ever list accounts — it needs a nickname, a rating and an avatar to
 * render a row — while [viewers] counts subscriptions and stores no principal
 * at all, so it includes the guests that watching-without-an-account produces.
 * Reporting only the first is how a board with an audience reads as empty.
 *
 * Sent as one frame rather than two topics because they answer the same
 * question and would otherwise disagree for as long as the frames were apart.
 */
@JsonTypeName("StompGameAudienceDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class StompGameAudienceDto(
    @param:JsonProperty("vw")
    val viewers: Int,
    @param:JsonProperty("sp")
    val spectators: List<StompSpectatorDto>,
)
