package com.playchess2earn.chess.clienterror

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.util.Date

/**
 * The three hand-written queries, executed against a real Postgres.
 *
 * The listing's optional filters are `(:x is null or …)` parameters, and
 * that is exactly the shape Postgres refuses when it cannot type the null —
 * the first smoke test of the admin listing 500'd on `:since` with "could
 * not determine data type of parameter $5" after every mocked test had
 * passed. Only the engine that runs in production can say a query works.
 */
class ClientErrorRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var repository: ClientErrorRepository

    @Autowired
    private lateinit var jdbc: JdbcTemplate

    private fun report(
        kind: String = "FLUTTER",
        fingerprint: String = "deadbeef",
        message: String = "Bad state",
        userId: Long? = null,
    ) = repository.saveAndFlush(
        ClientError(kind = kind, message = message, fingerprint = fingerprint, userId = userId),
    )

    /** `created_at` is set by Hibernate; the retention tests need rows that look old. */
    private fun age(
        row: ClientError,
        to: Instant,
    ) {
        jdbc.update("update client_errors set created_at = ? where id = ?", Timestamp.from(to), row.id)
    }

    private val page = PageRequest.of(0, 50)

    @Test
    fun `the listing with no filters returns everything, newest first`() {
        val first = report(message = "first")
        val second = report(message = "second")

        age(first, Instant.now().minusSeconds(60))

        val found = repository.search(kind = null, userId = null, since = Date(0), pageable = page)

        assertThat(found.totalElements).isEqualTo(2)
        assertThat(found.content.map { it.message }).containsExactly("second", "first")
        assertThat(found.content.first().id).isEqualTo(second.id)
    }

    @Test
    fun `each filter narrows the listing on its own`() {
        report(kind = "FLUTTER", userId = 7L, message = "mine")
        report(kind = "NETWORK", userId = 7L, message = "also mine")
        report(kind = "FLUTTER", userId = 8L, message = "theirs")

        assertThat(repository.search("NETWORK", null, Date(0), page).content.map { it.message })
            .containsExactly("also mine")
        assertThat(repository.search(null, 8L, Date(0), page).content.map { it.message })
            .containsExactly("theirs")
        assertThat(repository.search("FLUTTER", 7L, Date(0), page).content.map { it.message })
            .containsExactly("mine")
    }

    @Test
    fun `since cuts off what came before it`() {
        val old = report(message = "old")

        report(message = "new")
        age(old, Instant.now().minusSeconds(3600))

        val found = repository.search(null, null, Date.from(Instant.now().minusSeconds(600)), page)

        assertThat(found.content.map { it.message }).containsExactly("new")
        assertThat(found.totalElements).isEqualTo(1)
    }

    @Test
    fun `the summary groups by fingerprint and kind, loudest first`() {
        report(fingerprint = "aaaaaaaa", kind = "NETWORK", message = "GET /players failed")
        report(fingerprint = "aaaaaaaa", kind = "NETWORK", message = "GET /players failed")
        report(fingerprint = "aaaaaaaa", kind = "NETWORK", message = "GET /players failed")
        report(fingerprint = "bbbbbbbb", kind = "FLUTTER", message = "Bad state")

        val groups = repository.summarise(Date(0), PageRequest.of(0, 10))

        assertThat(groups.map { it.fingerprint to it.count }).containsExactly("aaaaaaaa" to 3L, "bbbbbbbb" to 1L)
        assertThat(groups.first().kind).isEqualTo("NETWORK")
        assertThat(groups.first().sampleMessage).isEqualTo("GET /players failed")
        assertThat(groups.first().lastSeenAt).isNotNull()
    }

    @Test
    fun `the summary honours its window and its limit`() {
        val stale = report(fingerprint = "cccccccc")

        report(fingerprint = "dddddddd")
        report(fingerprint = "eeeeeeee")
        age(stale, Instant.now().minusSeconds(7200))

        val recent = repository.summarise(Date.from(Instant.now().minusSeconds(3600)), PageRequest.of(0, 10))

        assertThat(recent.map { it.fingerprint }).containsExactlyInAnyOrder("dddddddd", "eeeeeeee")
        assertThat(repository.summarise(Date(0), PageRequest.of(0, 1))).hasSize(1)
    }

    @Test
    fun `the retention delete takes only what is past the cutoff`() {
        val old = report(message = "old")
        val older = report(message = "older")

        report(message = "fresh")
        age(old, Instant.now().minusSeconds(86_400 * 31))
        age(older, Instant.now().minusSeconds(86_400 * 40))

        val deleted = repository.deleteOldestBatch(Date.from(Instant.now().minusSeconds(86_400 * 30)))

        assertThat(deleted).isEqualTo(2)
        assertThat(repository.findAll().map { it.message }).containsExactly("fresh")
    }
}
