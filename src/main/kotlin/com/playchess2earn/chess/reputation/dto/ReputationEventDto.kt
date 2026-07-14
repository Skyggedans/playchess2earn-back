package com.playchess2earn.chess.reputation.dto

import com.playchess2earn.chess.reputation.ReputationSource


/** One row in the reputation history list. [createdAt] is epoch milliseconds. */
data class ReputationEventDto(
    val id: Long,
    val delta: Int,
    val reason: String,
    val source: ReputationSource,
    val caseId: Long?,
    val gameId: String?,
    val createdAt: Long,
)
