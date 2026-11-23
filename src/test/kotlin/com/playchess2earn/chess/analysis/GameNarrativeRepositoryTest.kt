package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The recap's single flight, run on Postgres (EG-803). Two replicas serve the
 * public recap endpoint, so "one recap in one language is written by one
 * request at a time" has to be the database's to say: the service tests go
 * through a fake, and the claim statement is proved here or nowhere.
 */
class GameNarrativeRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var narratives: GameNarrativeRepository

    @Autowired private lateinit var jdbc: JdbcTemplate

    @Test
    fun `one claim on a round's recap in one language is taken, and the next is refused`() {
        assertThat(narratives.claim("g1", 1, "en", "a", TTL)).isEqualTo(1)
        assertThat(narratives.claim("g1", 1, "en", "b", TTL)).isEqualTo(0)

        assertThat(narratives.claim("g1", 1, "ru", "c", TTL)).isEqualTo(1)
        assertThat(narratives.claim("g1", 2, "en", "d", TTL)).isEqualTo(1)
        assertThat(narratives.claim("g2", 1, "en", "e", TTL)).isEqualTo(1)
    }

    @Test
    fun `a claim is not a recap, and the recap stored under it is read in its language only`() {
        narratives.claim("g1", 1, "en", "a", TTL)

        assertThat(narratives.findReadyText("g1", 1, "en")).isNull()
        assertThat(narratives.store("g1", 1, "en", "a", "A sharp game.")).isEqualTo(1)

        assertThat(narratives.findReadyText("g1", 1, "en")).isEqualTo("A sharp game.")
        assertThat(narratives.findReadyText("g1", 1, "ru")).isNull()
        assertThat(narratives.findReadyText("g1", 2, "en")).isNull()
    }

    @Test
    fun `a written recap is never claimed again, however old`() {
        narratives.claim("g1", 1, "en", "a", TTL)
        narratives.store("g1", 1, "en", "a", "A sharp game.")

        assertThat(narratives.claim("g1", 1, "en", "b", 0)).isEqualTo(0)
        assertThat(narratives.findReadyText("g1", 1, "en")).isEqualTo("A sharp game.")
    }

    @Test
    fun `a claim older than its lifetime is taken over, and the old claim can no longer store or release`() {
        narratives.claim("g1", 1, "en", "stale", TTL)
        jdbc.update("update game_narratives set claimed_at = now() - interval '1 hour' where game_id = 'g1'")

        assertThat(narratives.claim("g1", 1, "en", "fresh", TTL)).isEqualTo(1)

        assertThat(narratives.store("g1", 1, "en", "stale", "Late.")).isEqualTo(0)
        assertThat(narratives.release("g1", 1, "en", "stale")).isEqualTo(0)
        assertThat(narratives.store("g1", 1, "en", "fresh", "On time.")).isEqualTo(1)
        assertThat(narratives.findReadyText("g1", 1, "en")).isEqualTo("On time.")
    }

    @Test
    fun `a released claim frees the round for the next request, and a release never removes a recap`() {
        narratives.claim("g1", 1, "en", "a", TTL)

        assertThat(narratives.release("g1", 1, "en", "a")).isEqualTo(1)
        assertThat(narratives.claim("g1", 1, "en", "b", TTL)).isEqualTo(1)

        narratives.store("g1", 1, "en", "b", "A sharp game.")

        assertThat(narratives.release("g1", 1, "en", "b")).isEqualTo(0)
        assertThat(narratives.findReadyText("g1", 1, "en")).isEqualTo("A sharp game.")
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun `claims sent at once on separate connections are won by exactly one`() {
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(CLAIMS_AT_ONCE)

        try {
            val claims =
                (1..CLAIMS_AT_ONCE).map { n ->
                    pool.submit<Int> {
                        start.await(10, TimeUnit.SECONDS)
                        narratives.claim("race", 1, "en", "t$n", TTL)
                    }
                }

            start.countDown()

            assertThat(claims.sumOf { it.get(20, TimeUnit.SECONDS) }).isEqualTo(1)
        } finally {
            pool.shutdownNow()
            jdbc.update("delete from game_narratives where game_id = 'race'")
        }
    }

    private companion object {
        const val TTL = 600L
        const val CLAIMS_AT_ONCE = 8
    }
}
