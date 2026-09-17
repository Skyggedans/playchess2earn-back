package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.copy
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


/**
 * Write side for reputation. Applying an event logs it and moves the user's
 * headline score, clamped to 0..100 (the tested invariant). Serious,
 * tribunal-decided penalties will call this from the future Tribunal feature;
 * today the only caller is the automatic game-abandon hook (via the adapter).
 */
@Service
class ReputationService(
    private val userRepository: UserRepository,
    private val reputationEventRepository: ReputationEventRepository,
) {
    @IgnorableReturnValue
    @Transactional
    fun applyEvent(
        userId: Long,
        delta: Int,
        reason: String,
        source: ReputationSource,
        caseId: Long? = null,
        gameId: String? = null,
    ): ReputationEvent {
        val user = userRepository.findById(userId).orElseThrow {
            IllegalArgumentException("No user with id $userId")
        }

        val event = reputationEventRepository.save(
            ReputationEvent(
                user = user,
                delta = delta,
                reason = reason,
                source = source,
                caseId = caseId,
                gameId = gameId,
            ),
        )

        userRepository.save(user.copy(reputation = (user.reputation + delta).coerceIn(0, 100)))

        return event
    }
}
