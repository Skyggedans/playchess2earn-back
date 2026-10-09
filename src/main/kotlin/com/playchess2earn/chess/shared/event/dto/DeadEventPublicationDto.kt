package com.playchess2earn.chess.shared.event.dto

import com.fasterxml.jackson.annotation.JsonProperty

/** A publication that failed every resubmission it was allowed (EG-510). */
data class DeadEventPublicationDto(
    @param:JsonProperty("id")
    val id: String,
    @param:JsonProperty("listener")
    val listener: String,
    @param:JsonProperty("eventType")
    val eventType: String,
    /** The event as Modulith serialized it. */
    @param:JsonProperty("event")
    val event: String,
    @param:JsonProperty("publishedAt")
    val publishedAt: String,
    @param:JsonProperty("attempts")
    val attempts: Int,
    @param:JsonProperty("lastAttemptAt")
    val lastAttemptAt: String,
    @param:JsonProperty("deadAt")
    val deadAt: String,
)
