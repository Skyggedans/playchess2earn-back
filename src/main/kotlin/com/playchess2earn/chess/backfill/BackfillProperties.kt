package com.playchess2earn.chess.backfill

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * `backfill.mode` is the default for every repair; `backfill.runners.<name>`
 * overrides one — from the environment as `BACKFILL_RUNNERS_<NAME>`, which is
 * why a repair's name is a single lowercase word. `journal-limit` caps the
 * changes stored per run; the count stays exact. `lock-wait` is how long a
 * replica waits for the other one's backfills before it skips its own
 * ([BackfillLock]).
 */
@ConfigurationProperties(prefix = "backfill")
data class BackfillProperties(
    val mode: BackfillMode = BackfillMode.APPLY,
    val runners: Map<String, BackfillMode> = emptyMap(),
    val journalLimit: Int = 1000,
    val lockWait: Duration = Duration.ofMinutes(5),
) {
    fun modeFor(name: String): BackfillMode = runners[name] ?: mode
}
