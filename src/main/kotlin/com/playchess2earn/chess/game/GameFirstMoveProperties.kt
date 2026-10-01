package com.playchess2earn.chess.game

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * How long each side has for its first move of a round with a clock (EG-492).
 *
 * The clock starts on black's first move, so until then nothing was running: a
 * player who stayed connected and never moved held both stakes for up to a day.
 * When the window passes the round is voided against the player who did not
 * move — both stakes back, the cancel penalty theirs — and on an arena board
 * they lose the pairing. A board without a clock has no window.
 */
@ConfigurationProperties(prefix = "game.first-move")
data class GameFirstMoveProperties(
    /** Each side's time for its first move. */
    val timeout: Duration = Duration.ofSeconds(30),
    /** Master switch: with it off, a first move is never due. */
    val enabled: Boolean = true,
)
