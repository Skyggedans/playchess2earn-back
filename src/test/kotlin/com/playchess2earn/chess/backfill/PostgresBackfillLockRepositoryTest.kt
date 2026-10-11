package com.playchess2earn.chess.backfill

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

/**
 * The lock two replicas' boot backfills take turns on (EG-530), against the
 * real Postgres: a mock cannot say what another session sees, or what the
 * server does with a lock whose session is gone. Each "replica" is a lock of
 * its own over the shared pool, as each JVM has its own.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PostgresBackfillLockRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var dataSource: DataSource

    private val replicas = Executors.newCachedThreadPool()

    /** Opened by each test once it is done with the holder, so no thread outlives it parked. */
    private val release = CountDownLatch(1)

    @AfterEach
    fun stop() {
        release.countDown()
        replicas.shutdown()
        replicas.awaitTermination(10, TimeUnit.SECONDS)
    }

    /** The first replica, holding the lock until [release] opens. */
    private fun firstHolding(): Future<Boolean> {
        val holding = CountDownLatch(1)
        val first =
            replicas.submit<Boolean> {
                PostgresBackfillLock(dataSource).runHolding(Duration.ofSeconds(5)) {
                    holding.countDown()
                    release.await()
                }
            }

        assertThat(holding.await(10, TimeUnit.SECONDS)).describedAs("the first replica got the lock").isTrue()

        return first
    }

    /**
     * Sessions holding the backfill lock, read from a connection of the
     * test's own. A pooled connection that kept the lock would look free to
     * the next holder that happens to get that same session back, since a
     * session lock is re-entrant; pg_locks does not care which one asks.
     */
    private fun holders(): Int =
        JdbcTemplate(dataSource).queryForObject(
            """
            select count(*) from pg_locks
            where locktype = 'advisory' and objsubid = 2 and granted
              and classid = hashtext(?)::oid and objid = 0
            """.trimIndent(),
            Int::class.java,
            PostgresBackfillLock.LOCK_SPACE,
        )!!

    private fun secondWaiting(
        wait: Duration,
        ran: CountDownLatch,
    ): Future<Boolean> = replicas.submit<Boolean> { PostgresBackfillLock(dataSource).runHolding(wait) { ran.countDown() } }

    @Test
    fun `a second replica waits while the first holds the lock, and runs once it is let go`() {
        val first = firstHolding()
        val ran = CountDownLatch(1)
        val second = secondWaiting(Duration.ofSeconds(30), ran)

        assertThat(ran.await(2, TimeUnit.SECONDS)).describedAs("the second ran beside the first").isFalse()

        release.countDown()

        assertThat(first.get(10, TimeUnit.SECONDS)).isTrue()
        assertThat(second.get(10, TimeUnit.SECONDS)).isTrue()
        assertThat(ran.count).isZero()
    }

    @Test
    fun `a second replica that waits past its limit runs nothing`() {
        val first = firstHolding()
        var ran = false
        val started = System.nanoTime()

        val second = PostgresBackfillLock(dataSource).runHolding(Duration.ofSeconds(1)) { ran = true }

        assertThat(second).isFalse()
        assertThat(ran).isFalse()
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofSeconds(1), Duration.ofSeconds(5))

        release.countDown()

        assertThat(first.get(10, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `a replica that dies holding the lock lets it go with its connection`() {
        firstHolding()
        val ran = CountDownLatch(1)
        val second = secondWaiting(Duration.ofSeconds(30), ran)

        assertThat(ran.await(2, TimeUnit.SECONDS)).describedAs("the second ran beside the first").isFalse()

        // The way a killed JVM's session ends: the server drops its connection.
        // No Redis TTL and no lease to run out first.
        val terminated =
            JdbcTemplate(dataSource).queryForList(
                """
                select pg_terminate_backend(pid) from pg_locks
                where locktype = 'advisory' and objsubid = 2 and granted
                  and classid = hashtext(?)::oid and objid = 0
                """.trimIndent(),
                Boolean::class.java,
                PostgresBackfillLock.LOCK_SPACE,
            )

        assertThat(terminated).containsExactly(true)
        assertThat(second.get(10, TimeUnit.SECONDS)).isTrue()
        assertThat(ran.count).isZero()
    }

    @Test
    fun `a repair that fails lets the lock go and is the error the boot sees`() {
        // The boot fails on it; the next boot, on either replica, must not wait.
        assertThatThrownBy {
            PostgresBackfillLock(dataSource).runHolding(Duration.ZERO) { throw IllegalStateException("counter went backwards") }
        }.isInstanceOf(IllegalStateException::class.java).hasMessage("counter went backwards")

        assertThat(holders()).isZero()

        val next = replicas.submit<Boolean> { PostgresBackfillLock(dataSource).runHolding(Duration.ZERO) {} }

        assertThat(next.get(10, TimeUnit.SECONDS)).isTrue()
    }
}
