package com.playchess2earn.chess.backfill

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.sql.Connection
import java.time.Duration
import javax.sql.DataSource

/**
 * [BackfillLock] as a Postgres session advisory lock, held on a connection of
 * its own for the whole run.
 *
 * A session lock and not a transaction one, because the run is many
 * transactions (each plan, each apply, each journal row) and the lock spans
 * them all. The connection is in autocommit and holds no transaction, so a
 * waiting replica pins no snapshot and no table, and a migration's DDL never
 * queues behind it (EG-515).
 *
 * A replica that dies holding the lock loses its connection, and Postgres lets
 * the lock go with it: no TTL to outlast a long repair, and none to wait out.
 * The two-key form, as the arena's tick lock: the one-key space is the schema
 * bootstrap's.
 *
 * The wait is a poll of `pg_try_advisory_lock`, not a blocking call under
 * `lock_timeout`, so the pooled connection goes back with no session setting
 * changed.
 */
@Component
class PostgresBackfillLock(
    private val dataSource: DataSource,
) : BackfillLock {
    override fun runHolding(
        wait: Duration,
        work: () -> Unit,
    ): Boolean =
        dataSource.connection.use { connection ->
            connection.autoCommit = true

            if (!acquire(connection, wait)) return false

            try {
                work()
            } finally {
                release(connection)
            }

            true
        }

    private fun acquire(
        connection: Connection,
        wait: Duration,
    ): Boolean {
        val deadline = System.nanoTime() + wait.toNanos()

        if (tryLock(connection)) return true

        log.info("Backfills: another replica is running them; waiting up to {} for it to finish", wait)

        while (System.nanoTime() - deadline < 0) {
            Thread.sleep(POLL.toMillis())

            if (tryLock(connection)) return true
        }

        return false
    }

    private fun tryLock(connection: Connection): Boolean = connection.ask("select pg_try_advisory_lock(hashtext(?), 0)")

    /**
     * Logged, never thrown: a repair's own failure stays the one the boot
     * shows, and a boot whose repairs committed does not fail here. Unlocking
     * a lock this session holds fails only with the connection, and then the
     * session took the lock with it and the pool drops the connection.
     */
    private fun release(connection: Connection) {
        val released = runCatching { connection.ask("select pg_advisory_unlock(hashtext(?), 0)") }

        if (released.getOrNull() != true) {
            log.error("Backfills: the cluster lock could not be let go", released.exceptionOrNull())
        }
    }

    private fun Connection.ask(sql: String): Boolean =
        prepareStatement(sql).use { statement ->
            statement.setString(1, LOCK_SPACE)
            statement.executeQuery().use { it.next() && it.getBoolean(1) }
        }

    internal companion object {
        /** The first key of the two-key advisory lock; the second is 0. */
        const val LOCK_SPACE = "backfill"

        private val POLL: Duration = Duration.ofMillis(500)
        private val log = LoggerFactory.getLogger(PostgresBackfillLock::class.java)
    }
}
