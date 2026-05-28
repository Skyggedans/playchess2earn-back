package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonTypeName


/**
 * Public view of a game's recording. Returned by `GET /game/{gameId}/recording`
 * and consumed by the replay UI.
 *
 * - [mp4Url] is a presigned URL with a 1-hour lifetime, only set when
 *   [status] = `COMPLETED`. Frontend should pull a fresh DTO on expiry.
 * - [startedAt] / [endedAt] are Unix-epoch millis. Use [startedAt] as the
 *   time-zero when interpreting `move.videoOffsetMs` if needed.
 */
@JsonTypeName("RecordingDto")
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RecordingDto(
    @param:JsonProperty("roundNumber")
    val roundNumber: Int,

    @param:JsonProperty("status")
    val status: RecordingStatus,

    @param:JsonProperty("mp4Url")
    val mp4Url: String? = null,

    @param:JsonProperty("durationMs")
    val durationMs: Long? = null,

    @param:JsonProperty("startedAt")
    val startedAt: Long? = null,

    @param:JsonProperty("endedAt")
    val endedAt: Long? = null,

    @param:JsonProperty("error")
    val error: String? = null,
)
