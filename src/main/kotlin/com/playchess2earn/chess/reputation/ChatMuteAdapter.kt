package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.ChatMuteProvider
import com.playchess2earn.chess.user.ChatMuteSnapshot
import org.springframework.stereotype.Component

/**
 * Exposes a user's standing mute to the `user` and `chat` modules, implementing
 * the `user` module's [ChatMuteProvider] so neither need depend on
 * `reputation`. Mirrors [AccountLockAdapter].
 */
@Component
class ChatMuteAdapter(
    private val chatMuteService: ChatMuteService,
) : ChatMuteProvider {
    override fun muteFor(userId: Long): ChatMuteSnapshot? {
        val mute = chatMuteService.activeMute(userId) ?: return null

        return ChatMuteSnapshot(
            reason = mute.reason,
            caseId = mute.caseId,
            mutedAt = mute.mutedAt,
            mutedUntil = mute.mutedUntil,
        )
    }
}
