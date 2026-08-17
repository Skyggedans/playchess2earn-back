package com.playchess2earn.chess.lobby

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The terms of automatic pairing.
 *
 * Separate from the lobby board's own settings on purpose: the board is a manual
 * seek list where the human decides who to sit down with, and none of these
 * numbers apply to it.
 */
@ConfigurationProperties(prefix = "matchmaking")
data class MatchmakingProperties(
    /**
     * Half-width of the rating band a pairing may span. Both sides must accept
     * each other's band, so two players meet only inside the narrower of the two.
     */
    val ratingBand: Int = 200,
    /**
     * How long a proposed pairing waits for both confirmations before it is
     * refunded and both seekers go back into the queue.
     */
    val proposalTimeout: Duration = Duration.ofSeconds(8),
    /**
     * How long two players who just failed to confirm are kept apart. Without it
     * the engine re-proposes the same pair immediately and a player who declined
     * is stuck declining the same face forever.
     */
    val declineCooldown: Duration = Duration.ofSeconds(60),
    /**
     * How long two players who just finished a game are kept out of each other's
     * pairings.
     *
     * Not a nicety — it is the cheapest defence against win-trading through the
     * automatic pool. Without it two accounts can be seated together
     * indefinitely, which is a private money channel with a rating ladder
     * attached. Kept separate from [declineCooldown] so the two can be tuned
     * independently; they are different policies that happen to share a shape.
     */
    val repeatPairingCooldown: Duration = Duration.ofMinutes(20),
    /**
     * How long an unmatched seek survives. It is a ceiling, not a schedule — a
     * client that goes away without cancelling should not hold a queue slot for
     * the rest of the day.
     */
    val seekTtl: Duration = Duration.ofMinutes(10),
    /** How many recent pairings feed the "average wait" figure shown to seekers. */
    val waitSamples: Long = 50,
)
