package com.playchess2earn.chess.analysis.dto

/**
 * The AI-written narrative recap of a game round. `status` is `PENDING` while
 * the underlying engine analysis is still running (nothing to narrate yet),
 * `READY` once `text` holds the recap, `FAILED` if generation isn't
 * available, or `LOCKED` (EG-807) when the viewer may not read it: [reason]
 * is then `GAME_NOT_FINISHED` for an earlier round of a series still being
 * played, `SIGN_IN` for a guest and `UNLOCK` for a signed-in viewer who has
 * not unlocked the round.
 */
data class GameNarrativeDto(
    val status: String,
    val text: String? = null,
    val reason: String? = null,
)
