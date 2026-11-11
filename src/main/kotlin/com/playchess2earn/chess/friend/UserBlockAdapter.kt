package com.playchess2earn.chess.friend

import com.playchess2earn.chess.user.UserBlockProvider
import org.springframework.stereotype.Component

/** Answers the `user` module's block question from the block rows (EG-734). */
@Component
class UserBlockAdapter(
    private val userBlockRepository: UserBlockRepository,
) : UserBlockProvider {
    override fun hasBlocked(
        blockerId: Long,
        userId: Long,
    ): Boolean = userBlockRepository.existsByBlockerIdAndBlockedId(blockerId, userId)
}
