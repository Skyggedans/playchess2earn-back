package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.game.TrophyPort
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component


/**
 * Invalidates a player's trophy progress when they finish a game, implementing
 * the `game` module's [TrophyPort] so `game` need not depend on `trophy`.
 */
@Component
class TrophyAdapter(
    private val trophyService: TrophyService,
) : TrophyPort {
    override fun recordGameFinished(userId: Long) {
        try {
            trophyService.markStale(userId)
        } catch (e: Exception) {
            // Fail-soft: trophies are a cosmetic read model, and no bug in them
            // may break the game-finish path. A missed mark self-heals — the
            // read path's TTL recomputes the row anyway.
            log.warn("Failed to mark trophies stale for user {}: {}", userId, e.message)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TrophyAdapter::class.java)
    }
}
