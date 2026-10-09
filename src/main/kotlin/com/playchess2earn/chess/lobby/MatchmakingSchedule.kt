package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.config.SchedulingConfig
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Closes out pairings nobody confirmed.
 *
 * Runs on **every** node with no scheduler lock: a one-second clock that skips a
 * beat because another node held the lock would leave a player staring at an
 * expired offer, and the duplicate attempt is already a no-op —
 * [MatchmakingStore.claimExpiry] claims each expiry in Redis. Same reasoning as
 * the game timer and the puzzle deadline tick.
 *
 * There is no companion stale sweep: a seek carries its own TTL and owns nothing
 * — no row, no escrow — so one that is abandoned simply stops existing. Only a
 * pairing holds money, and only for the few seconds this tick covers.
 */
@Component
class MatchmakingSchedule(
    private val matchmakingService: MatchmakingService,
) {
    @Scheduled(fixedRate = DEADLINE_TICK_MS, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
    fun expirePairings() {
        try {
            matchmakingService.expireStalePairings()
        } catch (e: Exception) {
            // One bad pairing must not stop the tick for every other one.
            log.warn("Failed to expire matchmaking pairings: {}", e.message)
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(MatchmakingSchedule::class.java)

        private const val DEADLINE_TICK_MS = 1000L
    }
}
