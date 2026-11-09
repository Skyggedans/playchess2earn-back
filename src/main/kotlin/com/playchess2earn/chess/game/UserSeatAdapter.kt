package com.playchess2earn.chess.game

import com.playchess2earn.chess.user.UserSeatProvider
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Answers the `user` module's [UserSeatProvider] from the boards and their
 * games (EG-696): a nickname may not change while its owner holds a seat.
 *
 * A seat is held from the moment a board is posted until its game ends: while
 * the board waits for an opponent, for a short [GAME_START_WINDOW] after its
 * accept while it has no game yet (the ready event creates the game only after
 * the accept commits), and through every status a game can still be played or
 * answered in -- the opening wait, play itself, a draw or takeback offer, a
 * rematch offer. Past the window an ACCEPTED board with no game is an orphan
 * and holds nothing, as in [LiveRecordableSeatAdapter].
 */
@Component
class UserSeatAdapter(
    private val gameRepository: GameRepository,
) : UserSeatProvider {
    override fun isSeated(userId: Long): Boolean =
        gameRepository.existsOpenSeat(
            userId = userId,
            statuses = SEATED,
            since = Date.from(Instant.now().minus(GAME_START_WINDOW)),
        )

    companion object {
        /** The names of the statuses a game still has its players in. */
        internal val SEATED: List<String> =
            GameStatus.entries
                .filter { it.isInProgress || it == GameStatus.WAITING_FOR_OPPONENT || it == GameStatus.OFFER_REMATCH }
                .map { it.name }

        /** How long an accepted board with no game still holds its seats. */
        private val GAME_START_WINDOW: Duration = Duration.ofMinutes(2)
    }
}
