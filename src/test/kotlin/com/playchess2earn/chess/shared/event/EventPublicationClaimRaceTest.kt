package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Two replicas claiming one publication's resubmission at the same moment:
 * one of them gets it (EG-510).
 *
 * ShedLock does not promise one pass per period (EG-530), so the claim is what
 * keeps a publication from running twice. The first claim's transaction is
 * held open until the second is seen waiting on it in `pg_stat_activity`;
 * claims read before they write would both find nothing and both take it.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class EventPublicationClaimRaceTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var jdbc: JdbcTemplate

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private lateinit var attempts: EventPublicationAttempts

    private val now = Instant.parse("2026-10-09T10:00:00Z")
    private val cutoff = now.minus(Duration.ofMinutes(5))
    private val publication = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        ResourceDatabasePopulator(
            ClassPathResource("db/migration/V1__create_event_publication.sql"),
            ClassPathResource("db/migration/V131__event_publication_attempts.sql"),
        ).execute(jdbc.dataSource!!)

        attempts = EventPublicationAttempts(NamedParameterJdbcTemplate(jdbc))

        jdbc.update(
            """
            insert into event_publication (id, listener_id, event_type, serialized_event, publication_date)
            values (?, 'Listener.on(Event)', 'Event', '{}', ?)
            """.trimIndent(),
            publication,
            Timestamp.from(now.minus(Duration.ofMinutes(6))),
        )
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("delete from event_publication_attempts where publication_id = ?", publication)
        jdbc.update("delete from event_publication where id = ?", publication)
    }

    @Test
    fun `of two claims at once, the second waits for the first and takes nothing`() {
        val firstClaimed = CountDownLatch(1)
        val commit = CountDownLatch(1)

        val first =
            CompletableFuture.supplyAsync {
                TransactionTemplate(transactionManager).execute {
                    attempts.claim(publication, now, cutoff, MAX_ATTEMPTS).also {
                        firstClaimed.countDown()
                        commit.await(10, TimeUnit.SECONDS)
                    }
                }
            }

        assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue()

        val second = CompletableFuture.supplyAsync { attempts.claim(publication, now, cutoff, MAX_ATTEMPTS) }

        // Either the second claim is waiting on the first one's row, or it has
        // already answered without waiting -- which is the bug, and shows below.
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()

        while (!second.isDone && !waitingOnALock() && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }

        commit.countDown()

        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(1)
        assertThat(second.handle { taken, error -> error ?: taken }.get(10, TimeUnit.SECONDS)).isNull()
        assertThat(
            jdbc.queryForObject("select attempts from event_publication_attempts where publication_id = ?", Int::class.java, publication),
        ).isEqualTo(1)
    }

    private fun waitingOnALock(): Boolean =
        jdbc.queryForObject(
            "select count(*) from pg_stat_activity where datname = current_database() and wait_event_type = 'Lock'",
            Int::class.java,
        )!! > 0

    private companion object {
        const val MAX_ATTEMPTS = 5
    }
}
