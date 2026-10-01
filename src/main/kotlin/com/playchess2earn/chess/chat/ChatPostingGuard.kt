package com.playchess2earn.chess.chat

import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.ChatMuteProvider
import org.springframework.stereotype.Component

/**
 * Everything a message must survive before it is anybody else's problem.
 *
 * Lifted out of `ChatService` when direct messages arrived, so the documented
 * ORDER lives in one place rather than two: a person who is muted is told they
 * are muted, not that they are posting too fast.
 *
 * With `chat.limits.enabled` false only the empty check, the mute and the
 * hidden reply survive — a blank message is malformed input rather than a
 * limit, and a mute and a hidden message are Tribunal verdicts that a
 * flood-control switch has no business lifting.
 * Everything here is counted per user ACROSS all rooms, so a direct message is
 * not a new surface to evade a limit on.
 */
@Component
class ChatPostingGuard(
    private val rateLimiter: ChatRateLimiter,
    private val limits: ChatLimitsProperties,
    private val chatMuteProvider: ChatMuteProvider,
) {
    /**
     * Returns the text to store, or throws the refusal the sender should see.
     *
     * [replyTo] is the message being answered, as the caller resolved it in
     * the room.
     */
    fun check(
        userId: Long,
        raw: String,
        topic: String,
        replyTo: ChatMessage? = null,
    ): String {
        val content = ChatContentPolicy.normalize(raw)

        if (content.isBlank()) {
            throw ChatException(StompErrorCode.CHAT_MESSAGE_EMPTY, "Message is empty", topic, userId)
        }

        chatMuteProvider.muteFor(userId)?.let { mute ->
            throw ChatException(
                StompErrorCode.CHAT_MUTED,
                mute.mutedUntil?.let { "Muted until $it" } ?: "Muted",
                topic,
                userId,
            )
        }

        // A reply to a line the Tribunal hid would carry it back to the room in
        // its quote (EG-497). After the mute, because the likeliest sender is
        // that line's author, whom the same verdict muted; before the limiter,
        // because a refused reply must not charge it — its duplicate window
        // would turn the same words, sent again without the quote, into
        // "posting too fast".
        if (replyTo?.hidden == true) {
            throw ChatException(
                StompErrorCode.CHAT_REPLY_UNAVAILABLE,
                "The message you are replying to is no longer available",
                topic,
                userId,
            )
        }

        if (!limits.enabled) return content

        if (ChatContentPolicy.isTooLong(content, limits.maxLength)) {
            throw ChatException(
                StompErrorCode.CHAT_MESSAGE_TOO_LONG,
                "Message is longer than ${limits.maxLength} characters",
                topic,
                userId,
            )
        }

        val verdict = rateLimiter.check(userId, content)

        if (verdict != ChatRateVerdict.ALLOWED) {
            throw ChatException(
                StompErrorCode.CHAT_RATE_LIMITED,
                "Posting too fast ($verdict)",
                topic,
                userId,
            )
        }

        return content
    }
}
