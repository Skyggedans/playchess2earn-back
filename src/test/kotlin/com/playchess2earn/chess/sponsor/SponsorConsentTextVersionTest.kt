package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.FileSystemResource
import java.io.File

/**
 * The version stamped on each consent names the sentence agreed to. EG-604
 * reworded all three — a withdrawal takes the person off the brand's list at
 * once, rather than "the brand is told", which nothing did — so both numbers
 * moved to 2026-10-17, in the code's defaults and in application.yml, which
 * is what an unconfigured deployment actually runs on. EG-747 renamed the
 * platform to PlayInChess inside all three, which moved both to 2026-11-16.
 */
class SponsorConsentTextVersionTest {
    @Configuration
    @EnableConfigurationProperties(SponsorProperties::class)
    class Registration

    @Test
    fun `both consent texts are versioned 2026-11-16 by default`() {
        val properties = SponsorProperties()

        assertThat(properties.consentTextVersion).isEqualTo(REWORDED)
        assertThat(properties.mediaConsentTextVersion).isEqualTo(REWORDED)
    }

    @Test
    fun `application yml stamps both consent texts 2026-11-16 when nothing overrides it`() {
        ApplicationContextRunner()
            .withUserConfiguration(Registration::class.java)
            .withInitializer { context ->
                YamlPropertySourceLoader()
                    .load("application.yml", FileSystemResource(File(MAIN_RESOURCES, "application.yml")))
                    .forEach { context.environment.propertySources.addLast(it) }
            }.run { context ->
                val properties = context.getBean(SponsorProperties::class.java)

                assertThat(properties.consentTextVersion).isEqualTo(REWORDED)
                assertThat(properties.mediaConsentTextVersion).isEqualTo(REWORDED)
            }
    }

    private companion object {
        const val REWORDED = "2026-11-16"

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        val MAIN_RESOURCES = File("src/main/resources")
    }
}
