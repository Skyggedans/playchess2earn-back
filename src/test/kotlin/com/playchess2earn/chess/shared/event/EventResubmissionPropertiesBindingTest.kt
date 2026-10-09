package com.playchess2earn.chess.shared.event

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.core.io.FileSystemResource
import java.io.File
import java.time.Duration

/**
 * The resubmission's knobs are environment variables an operator sets on the
 * pc2e service (EG-510): application.yml maps each one onto
 * `events.resubmission.*`, and docker-compose.yml passes it into the
 * container -- a variable the compose file does not list never reaches the
 * app. Bound here from the real application.yml and a real environment
 * property source.
 */
class EventResubmissionPropertiesBindingTest {
    @Configuration
    @EnableConfigurationProperties(EventResubmissionProperties::class)
    class Registration

    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(Registration::class.java)
            .withInitializer { context ->
                YamlPropertySourceLoader()
                    .load("application.yml", FileSystemResource(File(MAIN_RESOURCES, "application.yml")))
                    .forEach { context.environment.propertySources.addLast(it) }
            }

    @Test
    fun `with nothing set, a pass a minute, five minutes' age, twenty at a time, dead after five`() {
        runner.run { context ->
            assertThat(context.getBean(EventResubmissionProperties::class.java)).isEqualTo(
                EventResubmissionProperties(
                    rate = Duration.ofMinutes(1),
                    olderThan = Duration.ofMinutes(5),
                    batch = 20,
                    maxAttempts = 5,
                ),
            )
        }
    }

    @Test
    fun `each knob is set from its environment variable`() {
        runner
            .withInitializer { context ->
                context.environment.propertySources.addFirst(
                    SystemEnvironmentPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        VARIABLES.zip(listOf("PT10S", "PT30S", "7", "3")).toMap(),
                    ),
                )
            }.run { context ->
                assertThat(context.getBean(EventResubmissionProperties::class.java)).isEqualTo(
                    EventResubmissionProperties(
                        rate = Duration.ofSeconds(10),
                        olderThan = Duration.ofSeconds(30),
                        batch = 7,
                        maxAttempts = 3,
                    ),
                )
            }
    }

    @Test
    fun `docker-compose yml passes each of them to the app`() {
        val compose = File("docker-compose.yml").readLines().map { it.trim() }

        assertThat(compose).containsAll(VARIABLES.map { "- $it" })
    }

    private companion object {
        val VARIABLES =
            listOf(
                "EVENTS_RESUBMISSION_RATE",
                "EVENTS_RESUBMISSION_OLDER_THAN",
                "EVENTS_RESUBMISSION_BATCH",
                "EVENTS_RESUBMISSION_MAX_ATTEMPTS",
            )

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        val MAIN_RESOURCES = File("src/main/resources")
    }
}
