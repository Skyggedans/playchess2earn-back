package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.chat.ChatCasePort
import org.springframework.stereotype.Component

/**
 * Opens a CHAT_ABUSE case for the `chat` module, implementing its
 * [ChatCasePort] so `chat` need not depend on `tribunal`. Mirrors
 * [TribunalAdapter] and [CollusionCaseAdapter].
 */
@Component
class ChatCaseAdapter(
    private val tribunalService: TribunalService,
) : ChatCasePort {
    override fun openChatAbuseCase(
        accusedNickname: String,
        reporterNickname: String,
        evidence: String,
    ): Long? = tribunalService.openChatAbuseCase(accusedNickname, reporterNickname, evidence)?.id
}
