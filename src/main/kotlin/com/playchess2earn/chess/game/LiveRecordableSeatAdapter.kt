package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LiveRecordableSeatPort
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Answers the `lobby` module's [LiveRecordableSeatPort] from the games being
 * played (GR-PRES-18).
 *
 * Lives here, not in `lobby`, because `game → lobby` already exists and
 * `lobby` imports nothing from `game`: asking `game` directly would close a
 * module cycle. The port inverts it, as `GameRoomReconciler` does for
 * `livekit`.
 *
 * A board counts while its game is in progress, and also for a short
 * [GAME_START_WINDOW] after its accept while it has no game yet: the ready
 * event creates the game only after the accept commits, so a board accepted a
 * moment ago has no game row. Past that window an ACCEPTED board with no game
 * is an orphan that GR-PRES-15 leaves waiting, and it holds no seat.
 */
@Component
class LiveRecordableSeatAdapter(
    private val gameRepository: GameRepository,
) : LiveRecordableSeatPort {
    override fun seatedAtLiveRecordableBoard(userId: Long): Boolean =
        gameRepository.existsLiveRecordableSeat(
            userId = userId,
            statuses = IN_PROGRESS,
            since = Date.from(Instant.now().minus(GAME_START_WINDOW)),
        )

    private companion object {
        /** The names of the statuses a game is played in, nothing else. */
        val IN_PROGRESS: List<String> = GameStatus.entries.filter { it.isInProgress }.map { it.name }

        /** How long an accepted board with no game still holds its seats. */
        val GAME_START_WINDOW: Duration = Duration.ofMinutes(2)
    }
}
