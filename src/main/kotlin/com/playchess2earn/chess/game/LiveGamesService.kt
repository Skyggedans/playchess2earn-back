package com.playchess2earn.chess.game

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.springframework.data.domain.PageRequest
import org.springframework.messaging.simp.SimpMessagingTemplate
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
 * Sends through SimpMessagingTemplate directly rather than StompSendEvent:
 * the after-commit event path exists to defer sends until a writing business
 * transaction commits, and Spring Modulith persists every such event into
 * EVENT_PUBLICATION — an INSERT that is both illegal inside this read-only
 * transaction and pointless churn for an ephemeral periodic snapshot.
 */
@Service
class LiveGamesService(
    private val gameMapper: GameMapper,
    private val gameRepository: GameRepository,
    private val socket: SimpMessagingTemplate,
) {
    @Transactional(readOnly = true)
    @Scheduled(fixedRateString = "\${live-games.publish-rate-ms:5000}")
    // Run once per tick across the cluster, not once per node. lockAtLeastFor ~ one
    // publish interval so a second node's offset tick in the same window is skipped
    // (one broadcast per interval cluster-wide); lockAtMostFor frees the lock if a
    // node dies mid-publish. Values assume the ~5s default rate.
    @SchedulerLock(name = "publishLiveGames", lockAtLeastFor = "PT4S", lockAtMostFor = "PT15S")
    fun publishLiveGames() {
        val games = gameRepository
            .findTopRunning(RUNNING_STATUSES, PageRequest.of(0, TOP_GAMES_LIMIT))
            // The move list is the bulk of StompGameDto and preview boards only
            // need fen/lastMove — drop it to keep the snapshot compact.
            .map { gameMapper.mapToStompDto(it).copy(moves = null) }

        socket.convertAndSend(TOPIC_GAMES_LIVE, games)
    }

    companion object {
        const val TOPIC_GAMES_LIVE = "/topic/games/live"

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
