package com.playchess2earn.chess.shared.event

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.EnumerablePropertySource
import org.springframework.core.io.FileSystemResource
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.modulith.events.core.PublicationTargetIdentifier
import org.springframework.modulith.events.core.TargetEventPublication
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter
import org.springframework.transaction.event.TransactionalEventListener
import java.io.File
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A booting replica resubmits nothing (EG-510).
 *
 * With `republish-outstanding-events-on-restart` on, Modulith's multicaster
 * resubmitted every incomplete publication while the context was still being
 * refreshed: with no age limit, so the other replica's events in flight ran
 * twice in a rolling deploy; before the STOMP relay ran, so a replayed push
 * was lost and its publication marked done; and a publication that always
 * fails, at every boot for good. Resubmission is the job of
 * [EventPublicationResubmission] now, which waits for all three.
 *
 * Checked with Modulith's own multicaster and registry, over an outbox in
 * memory that already holds an incomplete publication when the context starts.
 */
class EventReplayAtBootTest {
    @Test
    fun `no configuration file turns Modulith's replay at boot on, and application yml turns it off`() {
        assertThat(configFiles()).isNotEmpty().allSatisfy { file ->
            assertThat(settingsOf(file)[REPUBLISH])
                .describedAs("%s in %s", REPUBLISH, file.name)
                .isNotEqualTo("true")
        }
        assertThat(settingsOf(File(MAIN_RESOURCES, "application.yml"))[REPUBLISH]).isEqualTo("false")
    }

    @Test
    fun `a replica booting with the application's setting invokes no listener for a publication left incomplete`() {
        val republish = settingsOf(File(MAIN_RESOURCES, "application.yml"))[REPUBLISH] ?: "false"

        booting(republish).run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context.getBean(Recorder::class.java).heard).isEmpty()
        }
    }

    @Test
    fun `with the replay at boot on, the same boot does invoke it -- what the test above would see`() {
        booting("true").run { context ->
            assertThat(context.getBean(Recorder::class.java).heard).containsExactly(Ping("left over"))
        }
    }

    private fun booting(republish: String) =
        ApplicationContextRunner()
            .withUserConfiguration(SeededOutbox::class.java)
            .withPropertyValues("$REPUBLISH=$republish")

    data class Ping(
        val text: String,
    )

    /** Open throughout: the completion advisor proxies it by class, and a final getter would read the proxy's own, empty field. */
    open class Recorder {
        open val heard = CopyOnWriteArrayList<Ping>()

        @TransactionalEventListener
        open fun on(ping: Ping) {
            heard.add(ping)
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class SeededOutbox {
        /** One publication to [Recorder] that a replica stopped before completing. */
        @Bean
        fun eventPublicationRepository() =
            InMemoryOutbox().apply {
                val listener = Recorder::class.java.getMethod("on", Ping::class.java)
                val listenerId = TransactionalApplicationListenerMethodAdapter("", Recorder::class.java, listener).listenerId

                created.add(
                    TargetEventPublication.of(
                        Ping("left over"),
                        PublicationTargetIdentifier.of(listenerId),
                        Instant.parse("2026-10-09T09:00:00Z"),
                    ),
                )
            }

        @Bean
        fun transactionManager(): PlatformTransactionManager = NoTransactions()

        @Bean
        fun recorder() = Recorder()
    }

    private companion object {
        const val REPUBLISH = "spring.modulith.events.republish-outstanding-events-on-restart"

        // Read from the source tree: on the test classpath `application.yml` is
        // src/test/resources' copy, which replaces this one instead of merging.
        val MAIN_RESOURCES = File("src/main/resources")

        fun configFiles(): List<File> =
            MAIN_RESOURCES
                .listFiles { file -> file.name.matches(Regex("application(-.+)?\\.ya?ml")) }
                .orEmpty()
                .toList()

        fun settingsOf(file: File): Map<String, String> =
            YamlPropertySourceLoader()
                .load(file.name, FileSystemResource(file))
                .filterIsInstance<EnumerablePropertySource<*>>()
                .flatMap { source -> source.propertyNames.map { it to source.getProperty(it).toString() } }
                .toMap()
    }
}
