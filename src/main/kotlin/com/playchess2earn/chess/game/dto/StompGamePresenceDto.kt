package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName

/**
 * Who is currently connected to a live game, published on
 * `/topic/game/{id}/presence` whenever it changes.
 *
 * Kept off the game frame on purpose: presence is volatile and the game frame is
 * cached, so mixing them would serve a stale "opponent is offline" long after
 * they returned.
 *
 * In a Full game it also carries each seat's capture lapse (GR-PRES-17,
 * EG-639): as volatile as a dropped connection, and as much a deadline the
 * table has to see. A client that does not know the two fields never receives
 * them while no lapse runs.
 */
@JsonTypeName("StompGamePresenceDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
data class StompGamePresenceDto(
    @param:JsonProperty("id")
    val id: String,
    @param:JsonProperty("wo")
    val whiteOnline: Boolean,
    @param:JsonProperty("bo")
    val blackOnline: Boolean,
    /** Epoch ms at which the first offline player forfeits; null when both are here. */
    @param:JsonProperty("fd")
    val forfeitDeadline: Long? = null,
    /**
     * Epoch ms at which White loses the game for a lapsed capture
     * (GR-PRES-17); null when none runs.
     */
    @param:JsonProperty("wcd")
    val whiteCaptureDeadline: Long? = null,
    /**
     * Epoch ms at which Black loses the game for a lapsed capture
     * (GR-PRES-17); null when none runs.
     */
    @param:JsonProperty("bcd")
    val blackCaptureDeadline: Long? = null,
)
