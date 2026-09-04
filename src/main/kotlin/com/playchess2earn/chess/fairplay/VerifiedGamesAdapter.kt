package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.VerifiedGamesProvider
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/**
 * Counts today's scored games out of the detector's own table.
 *
 * `risk is not null` is the predicate that means "actually scored" — the same
 * one [FairPlayReportRepository.findRecentlyScoredNicknames] uses. A round the
 * detector looked at and declined to score is not a verified game, and counting
 * it would inflate a number the anti-cheat card puts in front of players.
 *
 * Memoised for a minute because the live pulse ticks every five seconds and this
 * figure moves on the order of minutes: without it the masthead would run twelve
 * `count(distinct ...)` queries a minute to publish the same answer.
 */
@Component
class VerifiedGamesAdapter(
    private val fairPlayReportRepository: FairPlayReportRepository,
    private val clock: Clock = Clock.systemUTC(),
) : VerifiedGamesProvider {
    private val memo = AtomicReference<Pair<Instant, Long>?>(null)

    override fun verifiedGamesToday(): Long {
        val now = clock.instant()
        val cached = memo.get()

        if (cached != null && cached.first.isAfter(now.minus(MEMO_FOR))) {
            return cached.second
        }

        val count = fairPlayReportRepository.countVerifiedGamesSince(Date.from(startOfUtcDay(now)))

        memo.set(now to count)

        return count
    }

    private fun startOfUtcDay(now: Instant): Instant = now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()

    private companion object {
        val MEMO_FOR: java.time.Duration = java.time.Duration.ofSeconds(60)
    }
}
