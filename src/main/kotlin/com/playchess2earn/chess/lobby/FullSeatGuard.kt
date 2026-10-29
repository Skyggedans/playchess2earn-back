package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * A player holds at most one Full seat outside tournaments (GR-PRES-18,
 * EG-639): one grant then belongs to one room, and one "Stop sharing" can
 * never lapse two games. Off tables are not limited.
 *
 * A player holds a Full seat while any one of these stands:
 * - a recordable board they posted or challenged with still waits;
 * - a Full matchmaking search of theirs runs, or a Full match offer of theirs
 *   waits for its confirmations;
 * - they sit at a Full board that is being played or was accepted moments ago
 *   ([LiveRecordableSeatPort], answered by `game`).
 *
 * A board whose round has ended holds no seat, with or without a rematch
 * offer standing: that offer never expires, so counting it would lock a player
 * out of Full play for as long as an opponent leaves it standing. A rematch is
 * asked the same question at the rematch itself.
 *
 * The caller asks [requireNoneHeld] before any lock, takes [claim] and asks
 * again under it, so of two Full requests by one player at the same moment the
 * second waits for the first and then sees what it wrote.
 */
@Component
class FullSeatGuard(
    private val lobbyRepository: LobbyRepository,
    private val store: MatchmakingStore,
    private val liveSeats: LiveRecordableSeatPort,
) {
    /**
     * Throws [CodedApiException] 409 [ApiErrorCode.FULL_TABLE_HELD] when
     * [userId] already holds a Full seat. Reads only, and takes no lock.
     */
    fun requireNoneHeld(userId: Long) {
        if (holdsFullSeat(userId)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.FULL_TABLE_HELD,
                "You already have a Full table — finish or cancel it first",
            )
        }
    }

    /**
     * [userId]'s Full-seat claim, held until the caller's transaction ends; the
     * second of two claims for one player waits here.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    fun claim(userId: Long) {
        lobbyRepository.lockFullSeat(userId)
    }

    private fun holdsFullSeat(userId: Long): Boolean =
        lobbyRepository.existsByCreatorIdAndRecordableAndStatus(userId, true, LobbyGameStatus.WAIT) ||
            searchesForFull(userId) ||
            liveSeats.seatedAtLiveRecordableBoard(userId)

    private fun searchesForFull(userId: Long): Boolean =
        store.seekOfUser(userId)?.criteria?.recordable == true ||
            store.pairingOfUser(userId)?.seekOf(userId)?.criteria?.recordable == true
}
