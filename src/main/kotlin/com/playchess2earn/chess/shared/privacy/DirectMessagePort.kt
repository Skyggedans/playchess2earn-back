package com.playchess2earn.chess.shared.privacy

import com.playchess2earn.chess.shared.exception.ApiErrorCode

/** Why one user may not open or post to a conversation with another. */
data class DirectMessageRefusal(
    val code: ApiErrorCode,
    val message: String,
)

/**
 * Whether [fromUserId] may message [toUserId].
 *
 * A port because the answer needs the recipient's `messagePolicy` and the
 * friendship between the two, and `chat` is a foundational module that must not
 * grow a dependency on either. The same shape as `ResponsiblePlayPort` and
 * `ReputationStandingPort`, for the same reason.
 */
interface DirectMessagePort {
    fun messageRefusal(fromUserId: Long, toUserId: Long): DirectMessageRefusal?
}
