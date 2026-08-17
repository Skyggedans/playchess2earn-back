package com.playchess2earn.chess.user

import java.util.Date

/** A user's standing chat mute, as the modules that must react to one see it. */
data class ChatMuteSnapshot(
    val reason: String,
    val caseId: Long?,
    val mutedAt: Date,
    /** Null = permanent — liftable only by a successful appeal. */
    val mutedUntil: Date?,
)

/**
 * Supplies a user's standing chat mute. Mutes live in the `reputation` module;
 * this port lets the foundational `user` module (for the `/user/@me` payload)
 * and `chat` (for its posting guard) read one without depending on
 * `reputation` — the implementing adapter lives in `reputation`, which already
 * depends on `user`, so the edge points the right way and no module cycle forms.
 *
 * Declared here rather than in `chat` for the same reason [AccountLockProvider]
 * is declared here rather than in `lobby`: `user` serves both consumers for
 * free, and declaring it in `chat` would force a new `reputation -> chat` edge —
 * a sanctions module depending on a chat module.
 */
interface ChatMuteProvider {
    fun muteFor(userId: Long): ChatMuteSnapshot?
}
