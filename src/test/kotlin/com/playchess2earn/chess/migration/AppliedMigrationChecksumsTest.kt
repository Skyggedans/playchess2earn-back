package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer

/**
 * Pins the checksum of every migration that production has already applied.
 *
 * Flyway validates checksums at every boot and refuses to start on a mismatch,
 * so editing an applied migration — a typo in a comment counts — is a
 * production outage that only shows up at deploy time. Here it shows up as a
 * red build. The rule it enforces is the one every migration tool has and
 * nobody remembers: an applied script is immutable; a change is a new version.
 *
 * It also pins what the bootstrap callback is NOT: nothing below V1 resolves,
 * so the callback can never become a migration by accident and start
 * appearing in the history of a database it must leave alone.
 */
class AppliedMigrationChecksumsTest {
    private val resolved by lazy {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .load()
            .info()
            .all()
            .associate { it.version.version to it.checksum }
    }

    private val pinned by lazy {
        javaClass.classLoader
            .getResource("db/applied-migration-checksums.txt")!!
            .readText()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .associate { line ->
                val (version, checksum) = line.split("=", limit = 2)

                version to checksum.toIntOrNull()
            }
    }

    @Test
    fun `no applied migration has been edited since it shipped`() {
        pinned.forEach { (version, checksum) ->
            assertThat(resolved[version])
                .describedAs("checksum of V$version (an applied migration must never change; add a new version instead)")
                .isEqualTo(checksum)
        }
    }

    @Test
    fun `every migration on the classpath is pinned`() {
        // A new migration adds its line here; forgetting it is what this says.
        assertThat(resolved.keys).isEqualTo(pinned.keys)
    }

    @Test
    fun `nothing resolves below V1`() {
        assertThat(resolved.keys.map { it.toInt() }.min()).isEqualTo(1)
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("checksums")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
