package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserBlockProvider
import com.playchess2earn.chess.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/**
 * Refuses a direct challenge across a block (EG-734).
 *
 * Asked before the board is created, so no stake is frozen and no invite goes
 * out for a challenge its target has said they do not want. Either way round:
 * a challenger who blocked the other player unblocks them first.
 *
 * One message for both, and it does not say "blocked": the refusal reads the
 * same as a player who takes no challenges, so nobody learns they were.
 */
@Component
class ChallengeBlockGuard(
    private val userRepository: UserRepository,
    private val userBlockProvider: UserBlockProvider,
) {
    /** [nickname] is the challenged player, or null for an open board. */
    fun requireMayChallenge(
        challenger: User,
        nickname: String?,
    ) {
        if (nickname == null) return

        val challengerId = challenger.id ?: return

        // An unknown name is the creation's own error to report.
        val challengedId = userRepository.findByNickname(nickname)?.id ?: return

        if (userBlockProvider.hasBlocked(blockerId = challengedId, userId = challengerId) ||
            userBlockProvider.hasBlocked(blockerId = challengerId, userId = challengedId)
        ) {
            throw ApiException(HttpStatus.FORBIDDEN, "This player does not accept challenges from you")
        }
    }
}
