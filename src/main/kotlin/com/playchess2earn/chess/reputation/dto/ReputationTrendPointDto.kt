package com.playchess2earn.chess.reputation.dto


/** One monthly point on the reputation trend line. [at] is epoch milliseconds. */
data class ReputationTrendPointDto(
    val at: Long,
    val score: Int,
)
