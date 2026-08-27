package com.playchess2earn.chess.presence

import com.playchess2earn.chess.PostgresRepositoryTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant

/**
 * The last-seen stamp, against the engine that has to run it.
 *
 * `stamp` is a native `insert … on conflict do update`, which nothing else in
 * the suite would execute: every other test here mocks its repositories. Three
 * things in it can only be checked by running it — that the upsert inserts on
 * first sight and updates afterwards, that `greatest` keeps the newer stamp
 * whichever order two concurrent writes land in, and that an `Instant` binds to
 * a `timestamp` column at all.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class UserPresenceRepositoryTest : PostgresRepositoryTest() {
    @Autowired
    private lateinit var repository: UserPresenceRepository

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private val earlier = Instant.parse("2026-08-27T18:00:00Z")
    private val later = Instant.parse("2026-08-27T21:30:00Z")

    /**
     * Each stamp in a transaction of its own, and committed.
     *
     * `@Modifying` needs one at all, and the class runs outside the ambient
     * `@DataJpaTest` transaction on purpose — inside it, `findById` would answer
     * from the same persistence context that issued the write and could confirm
     * a row the database never saw.
     */
    private fun stamp(
        userId: Long,
        at: Instant,
    ) {
        TransactionTemplate(transactionManager).executeWithoutResult { repository.stamp(userId, at) }
    }

    @Test
    fun `the first sighting inserts, the next one updates`() {
        stamp(4001L, earlier)

        assertThat(repository.findById(4001L).get().lastSeenAt).isEqualTo(earlier)

        stamp(4001L, later)

        assertThat(repository.findById(4001L).get().lastSeenAt).isEqualTo(later)
        assertThat(repository.findById(4001L)).isPresent()
    }

    @Test
    fun `an older stamp never overwrites a newer one`() {
        // Two tabs closing at once are two concurrent stamps for one account,
        // and they can reach the database in either order. Without `greatest`
        // the loser of that race would move the account's last sighting
        // backwards.
        stamp(4002L, later)
        stamp(4002L, earlier)

        assertThat(repository.findById(4002L).get().lastSeenAt).isEqualTo(later)
    }

    @Test
    fun `two accounts do not share a row`() {
        stamp(4003L, earlier)
        stamp(4004L, later)

        assertThat(repository.findById(4003L).get().lastSeenAt).isEqualTo(earlier)
        assertThat(repository.findById(4004L).get().lastSeenAt).isEqualTo(later)
    }

    @Test
    fun `an account nobody has seen has no row at all`() {
        assertThat(repository.findById(4005L)).isEmpty()
    }
}
