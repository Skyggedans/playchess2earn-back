package com.playchess2earn.chess.backfill

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource

/**
 * The operator's contract is environment variables. A repair's name is a
 * single lowercase word so that BACKFILL_RUNNERS_<NAME> lands on
 * `backfill.runners.<name>` under relaxed binding — pinned here from a real
 * environment property source, not a hand-built properties object.
 */
class BackfillPropertiesBindingTest {
    @Configuration
    @EnableConfigurationProperties(BackfillProperties::class)
    class Registration

    private val runner = ApplicationContextRunner().withUserConfiguration(Registration::class.java)

    @Test
    fun `the defaults apply everything`() {
        runner.run { context ->
            val properties = context.getBean(BackfillProperties::class.java)

            assertThat(properties.mode).isEqualTo(BackfillMode.APPLY)
            assertThat(properties.modeFor("seriesscore")).isEqualTo(BackfillMode.APPLY)
            assertThat(properties.journalLimit).isEqualTo(1000)
        }
    }

    @Test
    fun `one repair is overridden from the environment, the rest follow the default`() {
        runner
            .withInitializer { context ->
                // Only the source Spring knows as THE system environment gets the
                // BACKFILL_RUNNERS_SERIESSCORE -> backfill.runners.seriesscore mapping.
                context.environment.propertySources.replace(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        mapOf("BACKFILL_MODE" to "APPLY", "BACKFILL_RUNNERS_SERIESSCORE" to "DRY_RUN", "BACKFILL_JOURNAL_LIMIT" to "50"),
                    ),
                )
            }.run { context ->
                val properties = context.getBean(BackfillProperties::class.java)

                assertThat(properties.modeFor("seriesscore")).isEqualTo(BackfillMode.DRY_RUN)
                assertThat(properties.modeFor("gameduration")).isEqualTo(BackfillMode.APPLY)
                assertThat(properties.journalLimit).isEqualTo(50)
            }
    }

    @Test
    fun `every repair's name is one lowercase word, or its override could never bind`() {
        // The five names the documents and the compose file carry.
        assertThat(listOf("gameduration", "seriesscore", "ratinghistory", "serviceaccounts", "puzzleimport"))
            .allSatisfy { assertThat(it).matches("[a-z]+") }
    }
}
