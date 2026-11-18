package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.presence.OnlinePresenceService
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Cancels the open boards whose creator has gone (EG-780).
 *
 * A player joined YrdDU9vJ almost a day after the account that posted it had
 * left, and sat on its creator's first-move clock until the game aborted.
 * A creator is gone once they have no live session and were last seen before
 * the grace: a dropped connection or a reload comes back well inside it.
 *
 * Presence is read for the whole page at once to pick the candidates, then
 * once more for each candidate under its row lock, through
 * [LobbyService.expireGameIf] — the creator may have come back while the
 * sweep waited, and only that second answer cancels anything.
 */
@Component
class LobbyAwayCreatorSweep(
    private val lobbyRepository: LobbyRepository,
    private val lobbyService: LobbyService,
    private val presence: OnlinePresenceService,
) {
    /** Cancels the boards whose creator has been away for [grace] at [now], and answers how many. */
    fun expireAwayCreatorGames(
        now: Instant,
        grace: Duration,
    ): Int {
        val cutoff = now.minus(grace)
        // A board younger than the grace cannot have a creator away for longer.
        val ids = lobbyRepository.findWaitingIdsCreatedBefore(Date.from(cutoff), PageRequest.of(0, PAGE))

        if (ids.isEmpty()) return 0

        val boards = lobbyRepository.findAllById(ids)
        val creators = boards.mapNotNull { it.creator.id }.toSet()
        val online = presence.areOnline(creators)
        val lastSeen = presence.lastSeenAt(creators - online)

        return boards
            .filter { board -> board.creator.id?.let { it !in online && isBefore(lastSeen[it], cutoff) } == true }
            .count { board ->
                runCatching { lobbyService.expireGameIf(board.id) { isAway(it, cutoff) } }
                    .onFailure { log.warn("Could not expire lobby board {} of an away creator: {}", board.id, it.message) }
                    .getOrDefault(false)
            }
    }

    /** The same question as the page asked, for one board read again under its lock. */
    private fun isAway(
        board: LobbyGame,
        cutoff: Instant,
    ): Boolean {
        val creatorId = board.creator.id ?: return false

        if (board.createdAt?.toInstant()?.isBefore(cutoff) != true) return false

        return !presence.isOnline(creatorId) && isBefore(presence.lastSeenAt(creatorId), cutoff)
    }

    /** Never seen counts as long gone: the board itself is older than the grace. */
    private fun isBefore(
        lastSeen: Instant?,
        cutoff: Instant,
    ): Boolean = lastSeen?.isBefore(cutoff) ?: true

    companion object {
        private val log = LoggerFactory.getLogger(LobbyAwayCreatorSweep::class.java)

        /** Every waiting board, in practice: the lobby holds tens, not hundreds. */
        private const val PAGE = 500
    }
}
