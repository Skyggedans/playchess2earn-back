package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.event.GameConcludedEvent
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Keeps the players catalog's read model in step with the rounds behind it.
 *
 * Two paths, and the second is not a fallback nobody exercises: the listener
 * makes a finished round visible on the board within a heartbeat, and the nightly
 * rebuild repairs whatever a dropped event, a restart mid-publication or a
 * hand-edited row left behind. Both call the same idempotent recompute, so
 * running them over each other cannot produce a number neither would have.
 */
@Component
class PlayerStatsProjectionService(
    private val writeRepository: PlayerStatsWriteRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val finishedStatusNames = GameStatus.FINISHED.map { it.name }

    /**
     * Recomputes both players of a concluded round.
     *
     * No `@Transactional` here, and there must not be one:
     * `@ApplicationModuleListener` already means `REQUIRES_NEW`, and a second
     * annotation stops the context from starting (`ModuleListenerAnnotationTest`).
     *
     * Fails soft. A projection is a cache; taking the event pipeline down over
     * one that could not be rebuilt would cost more than the stale row does, and
     * the nightly pass will pick it up.
     */
    @ApplicationModuleListener
    fun onGameConcluded(event: GameConcludedEvent) {
        try {
            writeRepository.refreshForGame(event.gameId, finishedStatusNames)
        } catch (e: Exception) {
            log.warn("Player stats refresh failed for game {}", event.gameId, e)
        }
    }

    /** Rebuilds every row. ShedLock so a cluster runs it once, not once per node. */
    @Scheduled(cron = "\${player.stats.recompute-cron:0 20 3 * * *}")
    @SchedulerLock(name = "recomputePlayerStats", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    fun recomputeAll() {
        writeRepository.refreshAll(finishedStatusNames)
    }
}
