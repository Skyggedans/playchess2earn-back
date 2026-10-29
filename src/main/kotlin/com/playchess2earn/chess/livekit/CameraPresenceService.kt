package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Records what LiveKit already tells us about each player's camera.
 *
 * The room name is the game id and the participant identity is
 * `player-{userId}` ([playerIdentity]), so every event carries everything
 * needed; the round is whichever one is current when the event lands, matching
 * how egress is started per round.
 *
 * Idempotent throughout — LiveKit retries on any non-2xx, so the same event can
 * arrive more than once, and a duplicate must not read as a second camera cut.
 *
 * Both writers stop under the master anti-cheat switch. Nothing reads this yet,
 * so gating it changes no behaviour today — but it is silent evidence collection
 * about whether a person's camera was on in their own room, and a switch that
 * promises the system "goes quiet" while still recording that is not quiet, it
 * is merely not acting yet. The check sits **inside the service** rather than in
 * the webhook's `when`, so the controller still answers 2xx and LiveKit does not
 * retry. Egress start/stop is untouched: that is the recording feature players
 * asked for, not a detector.
 */
@Service
class CameraPresenceService(
    private val repository: CameraPresenceRepository,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(CameraPresenceService::class.java)

    @Transactional
    fun markPublished(
        gameId: String,
        roundNumber: Int,
        identity: String,
    ) {
        if (!antiCheat.enabled) return

        val presence = loadOrCreate(gameId, roundNumber, identity)

        if (presence.hasPublished) return

        presence.hasPublished = true
        presence.firstPublishedAt = Instant.now()
        repository.save(presence)
    }

    /**
     * A camera that was on and is not any more.
     *
     * Only counted once it had been published: a player who never turned the
     * camera on has not "gone dark", they simply never appeared, and the two
     * mean different things to whoever reads this later.
     */
    @Transactional
    fun markDark(
        gameId: String,
        roundNumber: Int,
        identity: String,
    ) {
        if (!antiCheat.enabled) return

        val presence = repository.findByGameIdAndRoundNumberAndIdentity(gameId, roundNumber, identity) ?: return

        if (!presence.hasPublished) return

        presence.hasGoneDark = true
        presence.lastDarkAt = Instant.now()
        presence.darkEvents += 1
        repository.save(presence)

        log.info("Camera went dark for {} in game {} round {}", identity, gameId, roundNumber)
    }

    @Transactional(readOnly = true)
    fun presenceFor(
        gameId: String,
        roundNumber: Int,
    ): List<CameraPresence> = repository.findByGameIdAndRoundNumber(gameId, roundNumber)

    private fun loadOrCreate(
        gameId: String,
        roundNumber: Int,
        identity: String,
    ): CameraPresence =
        repository.findByGameIdAndRoundNumberAndIdentity(gameId, roundNumber, identity)
            ?: CameraPresence(gameId = gameId, roundNumber = roundNumber, identity = identity)
}
