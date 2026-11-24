package com.playchess2earn.chess.puzzle

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * The automatic half of the paid-puzzle payout review (EG-824): credits every
 * waiting payout whose reading is low and whose amount is small. ShedLock so
 * one node takes a tick; the conditional claim underneath would credit once
 * anyway, but there is no reason to race for it.
 */
@Component
class PuzzlePayoutReviewSchedule(
    private val reviewService: PuzzlePayoutReviewService,
) {
    @Scheduled(fixedDelayString = "\${puzzle.review.auto-credit-every:PT1M}")
    @SchedulerLock(
        name = "puzzlePayoutAutoCredit",
        lockAtLeastFor = "#{@lockWindows.atLeast('\${puzzle.review.auto-credit-every:PT1M}')}",
        lockAtMostFor = "#{@lockWindows.atMost('\${puzzle.review.auto-credit-every:PT1M}', 'PT5M')}",
    )
    fun autoCredit() {
        val credited = reviewService.autoCredit()

        if (credited > 0) log.info("Credited {} reviewed puzzle payout(s)", credited)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(PuzzlePayoutReviewSchedule::class.java)
    }
}
