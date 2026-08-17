package com.playchess2earn.chess.chat

/**
 * Opens a Tribunal case from a reported message.
 *
 * Declared here, in the consumer, and implemented by an adapter in `tribunal` —
 * the same shape as `complaint/TribunalPort` and `collusion/CaseOpeningPort`.
 * `tribunal` already depends on `chat`'s neighbours and `chat` has no reason to
 * know the Tribunal exists beyond this one call, so the edge points that way and
 * no module cycle forms.
 */
interface ChatCasePort {
    /**
     * Opens a CHAT_ABUSE case, or returns null when one already stands against
     * [accusedNickname].
     *
     * [evidence] is the reported text itself: unlike a game report, where the
     * panel replays the board, the whole of a chat case is what was said.
     */
    fun openChatAbuseCase(
        accusedNickname: String,
        reporterNickname: String,
        evidence: String,
    ): Long?
}
