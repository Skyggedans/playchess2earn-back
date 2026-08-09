package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The grace window a player gets when their realtime session drops mid-game.
 *
 * Stakes stay in escrow while it runs; when it expires the game is settled
 * against the disconnected player ([GameStatus.FORFEIT]). Their clock keeps
 * running throughout, so a short time control can still decide the game first —
 * whichever deadline comes first wins.
 */
@ConfigurationProperties(prefix = "game.disconnect")
data class GameDisconnectProperties(
    /** How long a player may stay offline before forfeiting. */
    val grace: Duration = Duration.ofSeconds(60),
    /** Master switch: with it off, a dropped session never forfeits a game. */
    val enabled: Boolean = true,
)
