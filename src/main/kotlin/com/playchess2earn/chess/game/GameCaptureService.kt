package com.playchess2earn.chess.game

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * Turns what the capture monitor reads in a Full game's room into the lapse
 * the table sees (GR-PRES-17, EG-639).
 *
 * A seat whose required capture is down arms one lapse, due
 * [GameCaptureProperties.lapse] after it was first seen down; a seat whose
 * capture is back stands it down. The presence frame carries the deadlines as
 * `wcd` / `bcd`, so it goes out again only when a lapse was armed or stood
 * down: the monitor reports every seat every few seconds, and a frame per
 * report would be noise.
 *
 * A seat whose player has a disconnect window arms no lapse: the disconnect
 * window governs, and a player who is gone cannot restore anything.
 *
 * What a lapse that runs out does is `GameService`'s: it sweeps the deadlines
 * and settles the game.
 */
@Service
class GameCaptureService(
    private val lapses: GameCaptureLapses,
    private val presence: GamePresenceService,
    private val properties: GameCaptureProperties,
) {
    private val log = LoggerFactory.getLogger(GameCaptureService::class.java)

    /**
     * The monitor's reading of one seat: lapsed arms one lapse (now + lapse),
     * not lapsed stands it down; a frame goes out only on a change.
     */
    fun observe(
        gameId: String,
        side: GameSide,
        lapsed: Boolean,
        now: Long = System.currentTimeMillis(),
    ) {
        val changed =
            if (lapsed && side !in presence.offlineDeadlines(gameId)) {
                val deadline = now + properties.lapse.toMillis()
                val armed = lapses.arm(gameId, side, deadline)

                if (armed) log.info("Capture of {} lapsed in game {}: the game is lost at {}", side, gameId, deadline)

                armed
            } else {
                val removed = lapses.disarm(gameId, side)

                if (removed) log.info("Capture lapse of {} in game {} stands down", side, gameId)

                removed
            }

        if (changed) presence.publishQuietly(gameId)
    }

    /**
     * Stands every lapse of [gameId] down: the room cannot be read, or the
     * round is not being recorded.
     */
    fun standDown(gameId: String) {
        val removed = GameSide.entries.map { side -> lapses.disarm(gameId, side) }

        if (removed.none { it }) return

        log.info("Capture lapses in game {} stand down: the rule cannot be applied", gameId)

        presence.publishQuietly(gameId)
    }
}
