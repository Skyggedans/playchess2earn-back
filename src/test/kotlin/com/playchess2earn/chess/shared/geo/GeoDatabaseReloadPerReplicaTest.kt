package com.playchess2earn.chess.shared.geo

import com.playchess2earn.chess.shared.geo.TinyCountryDatabase.ADDRESS
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor
import net.javacrumbs.shedlock.core.LockConfiguration
import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.core.SimpleLock
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Optional

/**
 * Every replica picks up a new GeoIP database (EG-522).
 *
 * Each replica reads the database into its own memory, so each must notice
 * the file the sidecar rewrote. The reload used to run under a cluster-wide
 * ShedLock: per period only the replica holding the lock reloaded, and the
 * other kept its old database -- or none, when the first file appeared after
 * boot -- so the two answered the same address differently, and a player
 * could be refused through one and let in through the other.
 *
 * Two resolvers stand for two replicas, each with its own registry; a tick
 * runs as the scheduler runs it, through ShedLock whenever the method asks
 * for a lock, with one lock store for both, as Redis is.
 */
class GeoDatabaseReloadPerReplicaTest {
    @TempDir
    lateinit var dir: Path

    private val locks = SharedLocks()

    private val database get() = dir.resolve("GeoLite2-Country.mmdb")

    @Test
    fun `both replicas pick up a new database on their own tick`() {
        TinyCountryDatabase.write(database, "DE", FIRST_BUILD)
        val one = Replica()
        val two = Replica()

        assertThat(listOf(one, two).map { it.resolver.countryOf(ADDRESS) }).containsExactly("DE", "DE")

        TinyCountryDatabase.write(database, "FR", SECOND_BUILD)
        one.tick()
        two.tick()

        assertThat(listOf(one, two).map { it.resolver.countryOf(ADDRESS) }).containsExactly("FR", "FR")
    }

    @Test
    fun `a database that first appears after boot is loaded by both replicas`() {
        val one = Replica()
        val two = Replica()

        TinyCountryDatabase.write(database, "FR", FIRST_BUILD)
        one.tick()
        two.tick()

        assertThat(listOf(one, two).map { it.resolver.countryOf(ADDRESS) }).containsExactly("FR", "FR")
    }

    @Test
    fun `each replica reports when the database it has loaded was built`() {
        val none = Replica()

        assertThat(none.build()).isZero()

        TinyCountryDatabase.write(database, "DE", FIRST_BUILD)
        val one = Replica()
        val two = Replica()

        assertThat(listOf(one, two).map { it.build() }).containsOnly(FIRST_BUILD.epochSecond.toDouble())

        TinyCountryDatabase.write(database, "FR", SECOND_BUILD)
        one.tick()

        // The other replica's tick has not come round yet: the gauges tell
        // the two apart, which is what they are for.
        assertThat(one.build()).isEqualTo(SECOND_BUILD.epochSecond.toDouble())
        assertThat(two.build()).isEqualTo(FIRST_BUILD.epochSecond.toDouble())

        two.tick()

        assertThat(two.build()).isEqualTo(SECOND_BUILD.epochSecond.toDouble())
    }

    private inner class Replica {
        private val registry = SimpleMeterRegistry()

        val resolver = MaxMindCountryResolver(GeoProperties(enabled = true, databasePath = database.toString()), registry)

        fun build(): Double = registry.get("geo.database.build.time").gauge().value()

        /** One run of the scheduled reload on this replica. */
        fun tick() {
            val lock = MaxMindCountryResolver::class.java.getMethod("reloadIfChanged").getAnnotation(SchedulerLock::class.java)

            if (lock == null) {
                resolver.reloadIfChanged()

                return
            }

            DefaultLockingTaskExecutor(locks).executeWithLock(
                Runnable { resolver.reloadIfChanged() },
                LockConfiguration(Instant.now(), lock.name, Duration.parse(lock.lockAtMostFor), Duration.parse(lock.lockAtLeastFor)),
            )
        }
    }

    /** ShedLock's lock store, in memory: held until the run's unlock time, as in Redis. */
    private class SharedLocks : LockProvider {
        private val heldUntil = mutableMapOf<String, Instant>()

        override fun lock(configuration: LockConfiguration): Optional<SimpleLock> {
            val until = heldUntil[configuration.name]

            if (until != null && until.isAfter(Instant.now())) return Optional.empty()

            heldUntil[configuration.name] = configuration.lockAtMostUntil

            return Optional.of(SimpleLock { heldUntil[configuration.name] = configuration.unlockTime })
        }
    }

    private companion object {
        val FIRST_BUILD: Instant = Instant.parse("2026-10-06T00:00:00Z")
        val SECOND_BUILD: Instant = Instant.parse("2026-10-09T00:00:00Z")
    }
}
