package com.playchess2earn.chess.chat

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Taking a convicted message out of circulation.
 *
 * Until this existed a GUILTY CHAT_ABUSE verdict muted the author and left the
 * message itself up — permanently, and publicly readable without
 * authentication. The outcome of a successful report was that the abuse stayed
 * and only its author was affected.
 *
 * Hiding, not deleting: the text is the evidence the panel judged, a case is
 * appealable, and a row that is gone cannot be restored. [ChatMessage.hidden]
 * takes it out of the history query and the broadcast; [ChatMessage.hiddenByCaseId]
 * records which case did it, so an appeal has something to reverse.
 *
 * No tombstone in the room. A chat log is append-only for the people reading it,
 * so a removed line leaves no visible gap for anybody who arrives later, and
 * announcing the removal to everyone who did not see the original only
 * advertises it.
 */
@Service
class ChatModerationService(
    private val chatRepository: ChatRepository,
    private val chatReportRepository: ChatReportRepository,
) {
    /**
     * Hide every message reported under [caseId]. Returns how many were hidden.
     *
     * Only the reported messages, not everything the author ever wrote: the
     * panel judged these lines, and a verdict is not a licence to erase a
     * history nobody reviewed.
     *
     * Never throws. It runs inside `TribunalService.resolve`'s transaction,
     * where an exception would roll back the verdict, the reputation penalty and
     * the mute along with it — losing the whole sentence over a failure to tidy
     * up after it.
     */
    @Transactional
    fun hideReportedMessages(caseId: Long): Int =
        runCatching {
            val messageIds = chatReportRepository.findAllByCaseId(caseId).map { it.messageId }.distinct()

            if (messageIds.isEmpty()) return@runCatching 0

            val messages = chatRepository.findAllById(messageIds).filterNot { it.hidden }

            messages.forEach { message ->
                chatRepository.save(message.copyHidden(caseId))
            }

            messages.size
        }.getOrDefault(0)
}

/**
 * A copy with the moderation flags set.
 *
 * Spelled out rather than a Kotlin `copy()` because [ChatMessage] is a JPA
 * entity, not a data class, and the id has to be carried over or the save
 * inserts a second row instead of updating this one.
 */
private fun ChatMessage.copyHidden(caseId: Long) =
    ChatMessage(
        id = id,
        type = type,
        content = content,
        game = game,
        lobbyGameId = lobbyGameId,
        systemCode = systemCode,
        params = params,
        fromUser = fromUser,
        toUser = toUser,
        gameMove = gameMove,
        replyTo = replyTo,
        read = read,
        hidden = true,
        hiddenByCaseId = caseId,
    )
