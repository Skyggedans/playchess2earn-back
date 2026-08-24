package com.playchess2earn.chess.shared.privacy

import com.playchess2earn.chess.shared.exception.CodedApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/**
 * The throw site for [DirectMessagePort], mirroring `ResponsibleGuard`.
 *
 * Consulted on every send and not only when a conversation is opened: a policy
 * can change and people unfriend each other, and the stricter reading — once a
 * thread exists both may always reply — would make `messagePolicy` a one-time
 * gate that anybody who slipped through keeps forever.
 */
@Component
class DirectMessageGuard(
    private val directMessagePort: DirectMessagePort,
) {
    fun refusalFor(fromUserId: Long, toUserId: Long): DirectMessageRefusal? =
        directMessagePort.messageRefusal(fromUserId, toUserId)

    fun requireCanMessage(fromUserId: Long, toUserId: Long) {
        refusalFor(fromUserId, toUserId)?.let {
            throw CodedApiException(HttpStatus.FORBIDDEN, it.code, it.message)
        }
    }
}
