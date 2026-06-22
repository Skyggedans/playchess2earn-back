package com.playchess2earn.chess.analysis.dto


/**
 * The AI-written narrative recap of a game round. `status` is `PENDING` while
 * the underlying engine analysis is still running (nothing to narrate yet),
 * `READY` once `text` holds the recap, or `FAILED` if generation isn't
 * available (no engine analysis, Gemini disabled / misconfigured).
 */
data class GameNarrativeDto(
    val status: String,
    val text: String? = null,
)
