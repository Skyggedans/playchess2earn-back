package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * The two windows a Full game holds its players to (GR-PRES-17, EG-639).
 *
 * From a round's recording start each player has [startWindow] to have every
 * required source live. After that a required source that goes down arms a
 * lapse of [lapse], and a lapse that runs out loses the game. These are the
 * rule's own numbers, not deployment settings: the yml spells them out and no
 * environment variable reaches them.
 */
@ConfigurationProperties(prefix = "game.capture")
data class GameCaptureProperties(
    /**
     * From a round's recording start, how long each player has to have every
     * required source live (GR-PRES-17).
     */
    val startWindow: Duration = Duration.ofSeconds(30),
    /**
     * How long a required source may stay down before the game is lost
     * (GR-PRES-17).
     */
    val lapse: Duration = Duration.ofSeconds(30),
)
