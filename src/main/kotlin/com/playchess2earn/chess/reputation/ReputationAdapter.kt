package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.game.ReputationPort
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Component


/**
 * Applies game-outcome reputation penalties, implementing the `game` module's
 * [ReputationPort] so `game` need not depend on `reputation`. Resolves the
 * nickname to a user id (reputation already depends on `user`) and delegates to
 * [ReputationService].
 */
@Component
class ReputationAdapter(
    private val reputationService: ReputationService,
    private val userRepository: UserRepository,
) : ReputationPort {
    override fun recordLeftGame(nickname: String, gameId: String) {
        val userId = userRepository.findByNickname(nickname)?.id ?: return

        reputationService.applyEvent(
            userId = userId,
            delta = LEFT_GAME_PENALTY,
            reason = "Left a game without resigning",
            source = ReputationSource.AUTO,
            gameId = gameId,
        )
    }

    private companion object {
        const val LEFT_GAME_PENALTY = -3
    }
}
