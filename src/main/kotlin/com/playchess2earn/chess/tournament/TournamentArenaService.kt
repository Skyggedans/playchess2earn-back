package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.event.TournamentGameReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

/**
 * The pairing loop: who plays whom, and on which board.
 *
 * Runs once a second per live tournament. Every player who is registered,
 * unpaused and not currently on a board goes back into the pool, and the pool
 * is walked in standings order — that is the whole of arena pairing, and it is
 * why finishing a game quickly is rewarded with another one immediately.
 *
 * The decision itself is [TournamentPairer], which is pure. This class does the
 * side effects: it reads the pool, asks for pairings, opens the games and
 * records them.
 *
 * A tick is three kinds of transaction. Its own holds the arena lock and
 * nothing else, from before the first read until the last board is in. Inside
 * it, the pairing is decided in a short transaction of its own, and each board
 * is opened in another: one board the database refuses would otherwise poison
 * a shared transaction, and every other board of the tick would go down with
 * it at commit.
 *
 * The tick's own transaction must not read a table. It waits for the others in
 * the application, where Postgres cannot see it: a table it had read would
 * keep a schema change queued behind it, every later lock on that table would
 * queue behind the schema change — the next board's included — and the tick
 * would wait on its board for ever.
 */
@Service
class TournamentArenaService(
    private val tournamentRepository: TournamentRepository,
    private val playerRepository: TournamentPlayerRepository,
    private val pairingRepository: TournamentPairingRepository,
    private val lobbyService: LobbyService,
    private val broadcaster: TournamentBroadcaster,
    private val properties: TournamentProperties,
    private val eventPublisher: ApplicationEventPublisher,
    private val viewerCountService: GameViewerCountService,
    transactionManager: PlatformTransactionManager,
) {
    private val ownTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    /**
     * Pairs whoever is waiting.
     *
     * Runs under the arena lock ([TournamentRepository.tryLockArena]), taken
     * before anything is read: two ticks that both read the free players before
     * either committed would seat them twice, and the board a player could not
     * play would score a forfeit against them. A tick that finds the lock held
     * does nothing — the holder is pairing this arena right now — and the next
     * one reads what the holder committed.
     */
    @Transactional
    fun tick(tournamentId: String) {
        if (!tournamentRepository.tryLockArena(tournamentId)) return

        val boards = ownTransaction.execute { plan(tournamentId) }.orEmpty()

        boards.forEach { board ->
            runCatching {
                ownTransaction.executeWithoutResult { open(tournamentId, board) }
            }.onFailure {
                log.warn(
                    "Failed to open a tournament pairing in {}: {}",
                    tournamentId,
                    it.message,
                )
            }
        }
    }

    /**
     * Decides who sits where, in a transaction of its own that ends before any
     * board is opened; see the class note for why the tick's cannot do it.
     */
    private fun plan(tournamentId: String): List<Board> {
        val tournament =
            tournamentRepository.findById(tournamentId).orElse(null) ?: return emptyList()

        // FINISHING deliberately does not pair: the clock has run out, and the
        // boards still open are being allowed to finish, not joined by new ones.
        if (tournament.status != TournamentStatus.RUNNING) return emptyList()

        val open = pairingRepository.findAllByTournamentIdAndFinishedAtIsNull(tournamentId)

        // Sampled here and not further down: the pairing pass returns early
        // when the pool is thin or nothing can be paired, which is exactly when
        // every board is full and the audience is at its largest. A sampler
        // below those guards would stop measuring at the peak it exists to
        // record. One pipelined Redis read, on a tick that already has the
        // live game list in hand.
        recordPeakViewers(tournament, open)

        val busy = open.flatMap { listOf(it.whiteUserId, it.blackUserId) }.toSet()

        val ranked =
            playerRepository
                .findRanked(tournamentId, PageRequest.of(0, POOL_LIMIT))
                .content
                .filter { it.status.isPairable && it.user.id !in busy }

        if (ranked.size < 2) return emptyList()

        val pairs =
            TournamentPairer.pair(
                pool =
                    ranked.map {
                        TournamentCandidate(
                            userId = it.user.id!!,
                            whiteCount = it.whiteCount,
                            gamesPlayed = it.gamesPlayed,
                        )
                    },
                recentOpponents = recentOpponents(tournamentId, ranked),
            )

        if (pairs.isEmpty()) return emptyList()

        val byId = ranked.associateBy { it.user.id!! }
        val boards = BoardAllocator(open.map { it.boardNumber }.toSet())
        var sequence = pairingRepository.maxSequence(tournamentId)

        return pairs.mapNotNull { pair ->
            val white = byId[pair.whiteUserId] ?: return@mapNotNull null
            val black = byId[pair.blackUserId] ?: return@mapNotNull null

            sequence += 1

            Board(white.id!!, black.id!!, sequence, boards.next())
        }
    }

    /**
     * Opens one board and records it, in the board's own transaction.
     *
     * Everything is read again here rather than carried over from the tick:
     * the tick's entities belong to its own session, and `LobbyGame.creator`
     * cascades a merge, which would write a detached organizer back over the
     * row as the tick read it.
     *
     * The pushes and notifications below are dispatched after this board's
     * commit, so a board that fails tells nobody to sit down.
     */
    private fun open(
        tournamentId: String,
        board: Board,
    ) {
        val tournament = tournamentRepository.findById(tournamentId).orElseThrow()
        val white = playerRepository.findById(board.whitePlayerId).orElseThrow().user
        val black = playerRepository.findById(board.blackPlayerId).orElseThrow().user

        val game =
            lobbyService.createTournamentPairing(
                tournamentId = tournament.id,
                organizer = tournament.organizer,
                white = white,
                black = black,
                variant = tournament.variant,
                timeLimit = tournament.timeLimit,
                timeMs = tournament.timeBaseMs,
                timeIncrementMs = tournament.timeIncrementMs,
                recordable = tournament.recordingMode.recordsGames,
            )

        pairingRepository.save(
            TournamentPairing(
                tournament = tournament,
                gameId = game.id,
                sequence = board.sequence,
                boardNumber = board.number,
                whiteUserId = white.id!!,
                blackUserId = black.id!!,
                startedAt = Instant.now(),
            ),
        )

        // Colour is per-player, so each side is told their own, not both.
        broadcaster.publishPaired(white.id!!, tournament.id, game.id, board.number, isWhite = true)
        broadcaster.publishPaired(black.id!!, tournament.id, game.id, board.number, isWhite = false)

        // The STOMP push only reaches a player who has the page open. The
        // tournament FAQ tells them it is safe to wait in another tab, so the
        // notification is what actually keeps that promise.
        eventPublisher.publishEvent(TournamentGameReadyEvent(white.id!!, game.id))
        eventPublisher.publishEvent(TournamentGameReadyEvent(black.id!!, game.id))
    }

    /**
     * Who each pooled player must not be given again.
     *
     * Only the last [TournamentProperties.rematchCooldown] opponents: one is
     * enough to stop the obvious back-to-back rematch without starving pairing
     * in a small field, where everyone has played everyone.
     */
    private fun recentOpponents(
        tournamentId: String,
        players: List<TournamentPlayer>,
    ): Map<Long, Set<Long>> {
        val depth = properties.rematchCooldown

        if (depth <= 0) return emptyMap()

        return players.associate { player ->
            val userId = player.user.id!!

            userId to
                pairingRepository
                    .findAllForPlayer(tournamentId, userId)
                    .takeLast(depth)
                    .mapNotNull { it.opponentOf(userId) }
                    .toSet()
        }
    }

    /** One board the tick decided on: who sits where, by tournament-player id. */
    private class Board(
        val whitePlayerId: Long,
        val blackPlayerId: Long,
        val sequence: Int,
        val number: Int,
    )

    /**
     * Hands out board numbers, lowest free first, so board 1 is always the top
     * of the standings and a finished board's number comes straight back.
     */
    private class BoardAllocator(
        taken: Set<Int>,
    ) {
        private val used = taken.toMutableSet()

        fun next(): Int {
            var candidate = 1

            while (candidate in used) {
                candidate += 1
            }

            used += candidate

            return candidate
        }
    }

    /**
     * Raises the tournament's high-water mark if more boards are open now than
     * ever before. The comparison lives in the update statement, so two nodes
     * ticking at once cannot let the smaller count land last.
     */
    private fun recordPeakViewers(
        tournament: Tournament,
        open: List<TournamentPairing>,
    ) {
        if (open.isEmpty()) return

        val rooms = open.map { GameViewerCountService.gameRoom(it.gameId) }
        val watching = viewerCountService.counts(rooms).values.sum()

        if (watching > tournament.peakViewers) {
            tournamentRepository.raisePeakViewers(tournament.id, watching)
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(TournamentArenaService::class.java)

        /**
         * How deep into the standings one tick will pair. Well above any
         * realistic simultaneous-free count, and a bound on the query.
         */
        const val POOL_LIMIT = 500
    }
}
