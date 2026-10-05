package com.playchess2earn.chess.game

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * One loss on the clock, as the sweep saw it: whose clock ran out, how much
 * was on it when the deadline was armed — the value stored on the last ply,
 * which a player who never moved never spent — how long they had been silent,
 * and whether their session was still up. [lateByMs] is set when the loser's
 * own move found the flag (EG-516): how long after it the move came.
 */
data class GameTimeout(
    val gameId: String,
    val roundNumber: Int,
    val loserSide: GameSide,
    val loserClockMs: Int,
    val silentMs: Long,
    val isLoserConnected: Boolean,
    val lateByMs: Long? = null,
)

/**
 * Tells three losses on the clock apart, because only one of them is news.
 *
 * `pc2e.game.timeouts{kind}`: `clock` — the loser had less than
 * [GameTimeoutProperties.frozenClock] left, time trouble, chess; `frozen` —
 * they had that much or more, their session was alive, and they made no move
 * at all: the client froze, which is how 9je9uqI5 was lost with ~154 s on the
 * clock and nothing on the server to say so; `offline` — plenty of time and
 * no session, which the disconnect forfeit should have settled first, so a
 * count here is the two paths disagreeing. A move that came after the flag is
 * `clock` whatever the last ply left (EG-516): the player was playing, a
 * moment too late.
 *
 * Every series is registered at zero when the bean is built: `increase()` has
 * no baseline for one that appears on its first event, and Prometheus refuses
 * a second registration under the same name with a different tag-key set.
 * The `frozen` case is also a WARN line with the game id — the alert says
 * something happened, the log says to whom.
 */
@Component
class GameTimeoutMetrics(
    registry: MeterRegistry,
    private val properties: GameTimeoutProperties,
) {
    private val counters: Map<String, Counter> =
        KINDS.associateWith { kind ->
            Counter
                .builder(METER)
                .description("Games lost on the clock, by what the loser was doing")
                .tag("kind", kind)
                .register(registry)
        }

    fun record(timeout: GameTimeout) {
        val kind = kindOf(timeout)

        counters.getValue(kind).increment()

        if (timeout.lateByMs != null) {
            log.info(
                "Game {} round {}: {} moved {} ms after the flag and lost on time",
                timeout.gameId,
                timeout.roundNumber,
                timeout.loserSide,
                timeout.lateByMs,
            )
        } else if (kind == FROZEN) {
            log.warn(
                "Game {} round {}: {} lost on time with {} ms on the clock and no move for {} s, session alive — a frozen client?",
                timeout.gameId,
                timeout.roundNumber,
                timeout.loserSide,
                timeout.loserClockMs,
                timeout.silentMs / MILLIS_PER_SECOND,
            )
        } else {
            log.info(
                "Game {} round {}: {} lost on time ({} ms left, {})",
                timeout.gameId,
                timeout.roundNumber,
                timeout.loserSide,
                timeout.loserClockMs,
                kind,
            )
        }
    }

    private fun kindOf(timeout: GameTimeout): String =
        when {
            timeout.lateByMs != null -> CLOCK
            timeout.loserClockMs < properties.frozenClock.toMillis() -> CLOCK
            timeout.isLoserConnected -> FROZEN
            else -> OFFLINE
        }

    companion object {
        const val METER = "pc2e.game.timeouts"
        const val CLOCK = "clock"
        const val FROZEN = "frozen"
        const val OFFLINE = "offline"
        private val KINDS = listOf(CLOCK, FROZEN, OFFLINE)
        private const val MILLIS_PER_SECOND = 1000L
        private val log = LoggerFactory.getLogger(GameTimeoutMetrics::class.java)
    }
}
