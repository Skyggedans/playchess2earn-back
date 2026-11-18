package com.playchess2earn.chess.lobby

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Periodically cancels the boards abandoned for longer than `lobby.stale.expire-after`
 * (EG-721), and the boards whose creator has had no live session for
 * `lobby.stale.creator-away-after` (EG-780). ShedLock so each runs once per
 * interval cluster-wide, not once per node. On the shared pool: they read rows
 * and move money, and no clock waits on them.
 */
@Component
class LobbyStaleSchedule(
    private val lobbyService: LobbyService,
    private val awayCreators: LobbyAwayCreatorSweep,
    private val props: LobbyStaleProperties,
    private val clock: Clock,
) {
    @Scheduled(fixedRateString = "\${lobby.stale.check-rate:PT15M}", initialDelayString = "PT2M")
    @SchedulerLock(
        name = "lobbyStaleBoards",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${lobby.stale.check-rate:PT15M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${lobby.stale.check-rate:PT15M}', 'PT10M')}",
    )
    fun expireStaleBoards() {
        if (!props.enabled) return

        val expired = lobbyService.expireStaleGames(clock.instant().minus(props.expireAfter))

        if (expired > 0) log.info("Cancelled {} lobby board(s) that waited longer than {}", expired, props.expireAfter)
    }

    @Scheduled(fixedRateString = "\${lobby.stale.creator-away-check-rate:PT15S}", initialDelayString = "PT1M")
    @SchedulerLock(
        name = "lobbyAwayCreatorBoards",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${lobby.stale.creator-away-check-rate:PT15S}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${lobby.stale.creator-away-check-rate:PT15S}', 'PT1M')}",
    )
    fun expireAwayCreatorBoards() {
        if (!props.enabled || !props.creatorAwayEnabled) return

        val expired = awayCreators.expireAwayCreatorGames(clock.instant(), props.creatorAwayAfter)

        if (expired > 0) log.info("Cancelled {} lobby board(s) whose creator was away for {}", expired, props.creatorAwayAfter)
    }

    companion object {
        private val log = LoggerFactory.getLogger(LobbyStaleSchedule::class.java)
    }
}
