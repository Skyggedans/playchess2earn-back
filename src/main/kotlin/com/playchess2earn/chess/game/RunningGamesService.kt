package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A player's running games -- the list a subscription to their `/running`
 * topic gets, and every push to it -- read from the games' rows (EG-517).
 *
 * It was a cached list that each change to a game rewrote: read, edited and
 * written back under a Redisson lock, from inside the game's transaction. The
 * cache is transaction-aware, so the write landed at the commit, after the
 * lock was gone, and two changes for one player on two replicas -- a game
 * ending on one, a move or a new game on the other -- edited the same list:
 * the one committed last undid the other, an ended game stayed listed or a
 * new one never was, and nothing expired it. A replica that died holding the
 * lock held every change to that player's games for the lock's 30 s, with
 * their rows locked. There is no list to keep in step now: a snapshot is one
 * indexed query, and a push is the same query, made once the change has
 * committed, so it holds whatever was committed before it.
 */
@Service
class RunningGamesService(
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val eventPublisher: ApplicationEventPublisher,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(RunningGamesService::class.java)

    // A transaction of its own: after a game's commit the finished one is
    // still bound to the thread, and a read joining it would get that
    // transaction's own copies of the games back.
    private val reading =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
            isReadOnly = true
        }

    /**
     * [userId]'s games as the rows have them now, the latest touched first:
     * every game under way, and a finished one whose rematch is on offer,
     * listed until the offer is answered, as the pushes always had it.
     */
    fun getRunningGames(userId: Long): List<StompGameDto> =
        reading
            .execute {
                gameRepository.findAllOfPlayer(userId, LISTED).map { gameMapper.mapToStompDto(it) }
            }.orEmpty()

    fun sendRunningGames(
        userId: Long,
        runningGames: List<StompGameDto>,
    ) {
        eventPublisher.publishEvent(StompSendToUserEvent(userId.toString(), USER_RUNNING, runningGames))
    }

    /**
     * Pushes both players of [game] their running games once the caller's
     * transaction has committed, read then, and never if it rolls back;
     * outside a transaction, at once. A push that fails costs the change
     * nothing: the next one, or the next subscription, reads the rows again.
     */
    fun updateCachesAndSend(game: Game) {
        val players = listOfNotNull(game.lobby.whitePlayer?.id, game.lobby.blackPlayer?.id).distinct()

        afterCommit {
            players.forEach {
                try {
                    sendRunningGames(it, getRunningGames(it))
                } catch (e: Exception) {
                    log.warn("Running games of user {} not pushed after game {} changed: {}", it, game.id, e.message)
                }
            }
        }
    }

    /**
     * Runs [action] once the surrounding transaction commits, and never if it
     * rolls back; outside a transaction, at once.
     *
     * On completion, as GameService's own helper: by then the finished
     * transaction's synchronizations are gone, so the push goes out there and
     * then. Anything that writes through the transaction-aware cache must run
     * here too: from `afterCommit` such a write is lost (EG-539).
     */
    private fun afterCommit(action: () -> Unit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action()

            return
        }

        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) action()
                }
            },
        )
    }

    companion object {
        private const val USER_RUNNING = "/running"

        /** The statuses the list shows. */
        private val LISTED = GameStatus.entries.filter { it.isInProgress } + GameStatus.OFFER_REMATCH
    }
}
