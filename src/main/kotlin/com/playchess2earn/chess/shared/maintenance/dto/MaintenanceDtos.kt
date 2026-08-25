package com.playchess2earn.chess.shared.maintenance.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import java.math.BigDecimal


/**
 * Whether the platform is down for work, and what the wall may promise.
 *
 * Answered with **HTTP 200 and a flag**, never with 503 — same shape as
 * [com.playchess2earn.chess.geo.dto.GeoStatusDto], and for the same reason: a
 * client has to be able to ask "are you down?" without the answer itself being
 * the refusal it is asking about.
 *
 * [backAt] is an explicit ISO-8601 string rather than a serialized `Instant`.
 * Nothing else in this application puts a `java.time` value on the wire, so the
 * format would otherwise depend on Jackson module defaults — a thing to be sure
 * of, in the one payload that has to work while everything else is broken.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class MaintenanceStatusDto(
    @param:JsonProperty("enabled")
    val enabled: Boolean,
    /** ISO-8601 UTC, e.g. `2026-08-25T06:30:00Z`. Null when nothing was promised. */
    @param:JsonProperty("backAt")
    val backAt: String? = null,
    /** Minutes until [backAt]; `0` once it has passed and the switch is still on. */
    @param:JsonProperty("etaMinutes")
    val etaMinutes: Int? = null,
    @param:JsonProperty("note")
    val note: String? = null,
    /** The caller's own frozen game. Null for a guest, or for nobody mid-game. */
    @param:JsonProperty("pausedGame")
    val pausedGame: MaintenancePausedGameDto? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class MaintenancePausedGameDto(
    @param:JsonProperty("gameId")
    val gameId: String,
    @param:JsonProperty("opponentNickname")
    val opponentNickname: String? = null,
    @param:JsonProperty("fen")
    val fen: String? = null,
    @param:JsonProperty("moveNumber")
    val moveNumber: Int? = null,
    @param:JsonProperty("whiteClockSeconds")
    val whiteClockSeconds: Int? = null,
    @param:JsonProperty("blackClockSeconds")
    val blackClockSeconds: Int? = null,
    @param:JsonProperty("stakeUsd")
    val stakeUsd: BigDecimal? = null,
    @param:JsonProperty("viewerSide")
    val viewerSide: String? = null,
)
