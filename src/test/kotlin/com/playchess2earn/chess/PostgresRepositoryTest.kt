package com.playchess2earn.chess

import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer

/**
 * Base class for repository tests that run against a real Postgres.
 *
 * These exist because the rest of the suite cannot catch a whole class of bug.
 * Every other test here mocks its repositories, so a query is never executed;
 * the schedule query shipped with an untyped null inside
 * `lower('%' || ? || '%')`, which Postgres resolves to `bytea` and then has no
 * `lower` overload for. Every lobby load 500'd and 490 green tests said nothing.
 *
 * An in-memory database would not have helped either: H2 and HSQL accept that
 * expression happily. Only the engine that actually runs in production can tell
 * us the query works — so that is what these run against.
 *
 * The schema is built by Hibernate from the entities, with Flyway off — see
 * `src/test/resources/application.yml` for why it has to be. These prove the
 * queries; they prove nothing about the migrations.
 *
 * The container is a singleton started once for the whole suite and never
 * stopped — Testcontainers' own reaper removes it when the JVM exits. Starting
 * one per class would multiply a ~2s startup by every test class for nothing.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
abstract class PostgresRepositoryTest {
    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("chess")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun datasource(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }
}
