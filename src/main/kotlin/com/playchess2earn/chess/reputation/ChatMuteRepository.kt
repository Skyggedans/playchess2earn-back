package com.playchess2earn.chess.reputation

import org.springframework.data.jpa.repository.JpaRepository

interface ChatMuteRepository : JpaRepository<ChatMute, Long> {
    /**
     * Every never-lifted mute for the user. Expiry is not a query predicate —
     * [ChatMute.isInForce] decides that, so a run-out term needs no sweeper.
     */
    fun findAllByUserIdAndLiftedAtIsNull(userId: Long): List<ChatMute>

    fun existsByCaseId(caseId: Long): Boolean

    /** The standing mute a case created, if it created one and it has not been lifted. */
    fun findByCaseIdAndLiftedAtIsNull(caseId: Long): ChatMute?
}
