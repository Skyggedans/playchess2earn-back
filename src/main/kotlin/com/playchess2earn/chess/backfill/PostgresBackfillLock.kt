package com.playchess2earn.chess.backfill

import org.springframework.stereotype.Component
import java.time.Duration
import javax.sql.DataSource

/** [BackfillLock] in Postgres. Scaffolding: it holds nothing yet. */
@Component
class PostgresBackfillLock(
    @Suppress("unused") private val dataSource: DataSource,
) : BackfillLock {
    override fun runHolding(
        wait: Duration,
        work: () -> Unit,
    ): Boolean {
        work()

        return true
    }

    internal companion object {
        /** The first key of the two-key advisory lock; the second is 0. */
        const val LOCK_SPACE = "backfill"
    }
}
