package com.playchess2earn.chess.presence

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.RedisTest
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.shared.replica.ReplicaProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * A last-seen stamp the database refuses must cost a session's arrival or
 * departure nothing (EG-504).
 *
 * The Redis half of a departure cannot be taken back: once the Lua call has
 * removed the last session, the player is offline, and the grace windows must
 * follow. The stamp used to run in the same transaction as the call that made
 * the departure, and a failed SQL statement marks that transaction
 * rollback-only even when the exception is caught. The commit then threw after
 * Redis had said "last", and nobody armed a window.
 *
 * A real database and a real transaction manager, then: a mock repository
 * that throws cannot mark anything rollback-only. The stamp is a moment past
 * the end of Postgres's `timestamp` range, which no INSERT accepts.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(OnlinePresenceService::class, OnlinePresenceStampFailureTest.Beans::class)
class OnlinePresenceStampFailureTest : PostgresRepositoryTest() {
    @TestConfiguration
    class Beans {
        @Bean
        fun redisTemplate(): RedisTemplate<String, Any> = RedisTest.redisTemplate

        /** Every stamp it dates lies past the end of the `timestamp` range. */
        @Bean
        fun clock(): Clock = Clock.fixed(PAST_THE_RANGE, ZoneOffset.UTC)

        @Bean
        fun replica(clock: Clock) = Replica(RedisTest.redisTemplate, ReplicaProperties(), clock)
    }

    @Autowired
    private lateinit var service: OnlinePresenceService

    @Autowired
    private lateinit var replica: Replica

    @Test
    fun `a stamp the database refuses costs the arrival and the departure nothing`() {
        replica.refresh()

        assertThat(service.markOnline(USER, "s1")).isTrue()
        assertThat(service.markOffline(USER, "s1")).isTrue()
    }

    @Test
    fun `a stamp the database refuses costs a pruned session's departure nothing`() {
        // No refresh may bring the mark back while the test prunes.
        replica.stop()
        replica.refresh()
        service.markOnline(USER + 1, "s1")
        RedisTest.redisTemplate.delete(Replica.markKey(replica.id))

        assertThat(service.pruneSession(replica.id, USER + 1, "s1", PAST_THE_RANGE)).isTrue()
    }

    private companion object {
        const val USER = 9_101L
        val PAST_THE_RANGE: Instant = Instant.parse("+300000-01-01T00:00:00Z")
    }
}
