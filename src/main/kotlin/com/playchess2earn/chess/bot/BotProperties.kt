package com.playchess2earn.chess.bot

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The bots (EG-882). [enabled] switches them off altogether: no move, no
 * answer, no showcase — a bot game already on then waits, and is settled as
 * any abandoned game is.
 */
@ConfigurationProperties(prefix = "bots")
data class BotProperties(
    val enabled: Boolean = true,
    /** How often the bots look for a turn to play or an offer to decline. */
    val tickMs: Long = 1_000,
    val showcase: Showcase = Showcase(),
) {
    /**
     * Bot-against-bot boards kept running so the Watch page is never empty:
     * [classic] classic and [antichess] antichess games, topped up every
     * [checkRate].
     */
    data class Showcase(
        val enabled: Boolean = true,
        val classic: Int = 2,
        val antichess: Int = 2,
        val checkRate: Duration = Duration.ofSeconds(20),
    )
}
