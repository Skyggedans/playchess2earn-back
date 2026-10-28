package com.playchess2earn.chess.sponsor

import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.stereotype.Component

/**
 * Lets one FUND frame per mission out per window (EG-626).
 *
 * `EG-597` pushes the fund meter to every holder of an open claim after each
 * promise, inline on the committing thread. That is fine for a mission with a
 * dozen holders and not fine for a popular one: ten thousand holders means ten
 * thousand frames every time somebody reaches the bar, and over the mission's
 * life (budget ÷ reward) × holders of them. No money is at risk — this is
 * relay load.
 *
 * `SET NX PX` is the whole mechanism: the first caller in the window writes
 * the key and may send, the rest find it there and do not. The meter they
 * would have been sent is not lost, only late — the next frame that does go
 * out carries the current numbers, because every frame is read off the
 * mission's row rather than accumulated.
 *
 * Redis rather than a field, because the window has to hold across replicas:
 * a per-JVM window would let one frame per replica per promise, which is the
 * same problem divided by the replica count.
 *
 * **Only the meter is throttled.** A mission that has run out or ended is
 * something players act on — a Claim button that cannot work is worse than a
 * mission that says it is out — so those frames never come through here.
 */
@Component
class MissionFundThrottle(
    private val redisTemplate: RedisTemplate<String, Any>,
    private val properties: SponsorProperties,
) {
    /**
     * Whether a FUND frame for [missionId] may go out now.
     *
     * Fails open. The frames are what the meter in front of a player is made
     * of, and dropping them because Redis could not answer would trade the
     * load this exists to cap for a worse outcome.
     */
    fun isWindowOpen(missionId: Long): Boolean =
        runCatching {
            redisTemplate
                .opsForValue()
                .setIfAbsent("$KEY_PREFIX$missionId", "1", properties.missionFundPushWindow) != false
        }.getOrElse { failure ->
            log.warn("Mission fund throttle unavailable, sending anyway: {}", failure.message)

            true
        }

    private companion object {
        const val KEY_PREFIX = "sponsor:mission:fund:"

        val log = LoggerFactory.getLogger(MissionFundThrottle::class.java)
    }
}
