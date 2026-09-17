package com.playchess2earn.chess.reputation

import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Write + read side of chat mutes. Mirrors [AccountLockService] field for field
 * and discipline for discipline, because it is the same kind of object: an
 * explicit, persisted sanction with a term.
 */
@Service
class ChatMuteService(
    private val chatMuteRepository: ChatMuteRepository,
    private val userRepository: UserRepository,
) {
    /**
     * Mutes [userId] until [until] (null = permanent). Idempotent twice over: an
     * account that already stands muted keeps its existing mute, and re-resolving
     * one case is a no-op. Returns the mute in force — new or pre-existing — or
     * null when [userId] does not resolve.
     *
     * Deliberately never throws: this runs inside `TribunalService.resolve`'s
     * transaction, so an exception would roll back the case status, the
     * reputation event and the verdict publish along with it. A sanction that
     * fails must cost the platform a sanction, not a verdict.
     */
    @IgnorableReturnValue
    @Transactional
    fun mute(
        userId: Long,
        reason: String,
        caseId: Long?,
        until: Date?,
    ): ChatMute? {
        val standing = activeMute(userId)

        if (standing != null) return standing

        if (caseId != null && chatMuteRepository.existsByCaseId(caseId)) return null

        val user = userRepository.findById(userId).orElse(null) ?: return null

        return chatMuteRepository.save(
            ChatMute(
                user = user,
                reason = reason,
                caseId = caseId,
                mutedAt = Date(),
                mutedUntil = until,
            ),
        )
    }

    /**
     * Lifts the mute [caseId] created, recording [reason]. Returns the lifted
     * row, or null when that case muted nobody. Mirrors `AccountLockService.lift`
     * exactly, because it is the same kind of object.
     */
    @IgnorableReturnValue
    @Transactional
    fun lift(caseId: Long, reason: String): ChatMute? {
        val standing = chatMuteRepository.findByCaseIdAndLiftedAtIsNull(caseId) ?: return null

        return chatMuteRepository.save(standing.copyLifted(liftedAt = Date(), liftReason = reason))
    }

    /**
     * [userId]'s mute in force, or null.
     *
     * Expiry is COMPUTED, never swept: no scheduler, no window in which a
     * run-out term still silences somebody, and no write on a read path. When
     * more than one unlifted mute exists (only reachable by a concurrent double
     * verdict), the one that ends LAST governs — a permanent mute always wins.
     */
    fun activeMute(userId: Long): ChatMute? {
        val now = Date()

        return chatMuteRepository
            .findAllByUserIdAndLiftedAtIsNull(userId)
            .filter { it.isInForce(now) }
            .maxByOrNull { it.mutedUntil?.time ?: Long.MAX_VALUE }
    }
}
