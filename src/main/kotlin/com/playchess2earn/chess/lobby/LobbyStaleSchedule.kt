package com.playchess2earn.chess.lobby

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * Periodically cancels the boards abandoned for longer than `lobby.stale.expire-after`
 * (EG-721). ShedLock so it runs once per interval cluster-wide, not once per
 * node. On the shared pool: it reads rows and moves money, and no clock waits
 * on it.
 */
@Component
class LobbyStaleSchedule(
    private val lobbyService: LobbyService,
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

    companion object {
        private val log = LoggerFactory.getLogger(LobbyStaleSchedule::class.java)
    }
}
