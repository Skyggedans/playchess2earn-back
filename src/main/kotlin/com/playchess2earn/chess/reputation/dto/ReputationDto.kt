package com.playchess2earn.chess.reputation.dto

import com.playchess2earn.chess.shared.reputation.ReputationBand


/**
 * The profile Reputation tab payload: the current [score], the [band] it falls
 * into, and a 12-month derived [trend] (oldest -> newest).
 */
data class ReputationDto(
    val score: Int,
    val band: ReputationBand,
    val trend: List<ReputationTrendPointDto>,
)
