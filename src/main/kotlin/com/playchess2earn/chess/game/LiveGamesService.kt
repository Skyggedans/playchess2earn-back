package com.playchess2earn.chess.game

import com.playchess2earn.chess.game.dto.WatchPulseDto
import com.playchess2earn.chess.shared.web.StompPushes
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Periodically broadcasts the state of the top running games (ranked by
 * bet + commission) on a public topic, so the anonymous home page can render
 * live preview boards. The snapshot is published unconditionally each tick so
 * new subscribers never wait for a change; per-move realtime is available by
 * additionally subscribing to /topic/game/{id} (already permitAll).
 *
 * Sends through [StompPushes] directly rather than StompSendEvent:
 * the after-commit event path exists to defer sends until a writing business
 * transaction commits, and Spring Modulith persists every such event into
 * EVENT_PUBLICATION — an INSERT that is both illegal inside this read-only
 * transaction and pointless churn for an ephemeral periodic snapshot.
 */
@Service
class LiveGamesService(
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val viewerCounts: GameViewerCountService,
    private val pushes: StompPushes,
    private val verifiedGames: VerifiedGamesProvider,
) {
    @Transactional(readOnly = true)
    @Scheduled(fixedRateString = "\${live-games.publish-rate-ms:5000}")
    // Run once per tick across the cluster, not once per node. lockAtLeastFor ~ one
    // publish interval so a second node's offset tick in the same window is skipped
    // (one broadcast per interval cluster-wide); lockAtMostFor frees the lock if a
    // node dies mid-publish. Both follow the rate (LockWindows).
    @SchedulerLock(
        name = "publishLiveGames",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${live-games.publish-rate-ms:5000}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${live-games.publish-rate-ms:5000}', 'PT15S')}",
    )
    fun publishLiveGames() {
        val games = gameRepository
            .findTopRunning(RUNNING_STATUSES, PageRequest.of(0, TOP_GAMES_LIMIT))
            // The move list is the bulk of StompGameDto and preview boards only
            // need fen/lastMove — drop it to keep the snapshot compact.
            .map { gameMapper.mapToStompDto(it).copy(moves = null) }

        // One Redis round trip for the whole snapshot, not one per board.
        val rooms = games.associate { it.id to GameViewerCountService.gameRoom(it.id) }
        val byRoom = viewerCounts.counts(rooms.values.toList())
        val viewers = rooms.mapValues { byRoom[it.value] ?: 0 }

        pushes.publish(TOPIC_GAMES_LIVE, games.map { it.copy(viewers = viewers[it.id] ?: 0) })

        // The masthead's own frame: the snapshot above is capped at thirty, so
        // it cannot say how many boards are actually live, and carries no total.
        pushes.publish(
            TOPIC_GAMES_LIVE_PULSE,
            WatchPulseDto(
                boards = gameRepository.countRunning(RUNNING_STATUSES),
                watching = viewers.values.sum(),
                // Memoised behind the port: this moves on the order of minutes
                // and the tick is five seconds.
                verifiedToday = verifiedGames.verifiedGamesToday(),
            ),
        )
    }

    companion object {
        const val TOPIC_GAMES_LIVE = "/topic/games/live"

        /** Under the live-games prefix, so it inherits its anonymous SUBSCRIBE rule. */
        const val TOPIC_GAMES_LIVE_PULSE = "/topic/games/live/pulse"

        private const val TOP_GAMES_LIMIT = 30

        private val RUNNING_STATUSES = listOf(
            GameStatus.START,
            GameStatus.PROGRESS,
            GameStatus.OFFER_DRAW,
            GameStatus.OFFER_REVERT_MOVE,
            GameStatus.REVERT_MOVE
        )
    }
}
