package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.shared.web.BrokerDown
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.modulith.events.core.EventPublicationRepository
import org.springframework.modulith.events.core.PublicationTargetIdentifier
import org.springframework.modulith.events.core.TargetEventPublication
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A push the broker refuses completes its event publication all the same
 * (EG-509).
 *
 * Modulith records a publication for every after-commit listener, a push
 * published outside a transaction included, and marks it complete only when
 * the listener returns. One that throws stays incomplete: a 30 s outage on the
 * stand left 32 `onStompSend` rows, replayed at the next boot before the relay
 * runs and lost there (EG-510). A stale frame is worth nothing later, so a
 * refused one must not be one of them.
 *
 * Checked with Modulith's own machinery rather than by asserting that the
 * listener returns: its multicaster, its registry and the advisor that marks a
 * publication complete, around the real listener, over an outbox in memory.
 * What this pins is the outbox, the thing that piled up, whatever the reason a
 * listener might have for throwing.
 */
class StompPushPublicationTest {
    private val broker = BrokerDown()

    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(Outbox::class.java)
            .withBean(AfterCommitListener::class.java, {
                AfterCommitListener(
                    mock(EmailService::class.java),
                    mock(LiveKitService::class.java),
                    mock(RecordingService::class.java),
                    broker.pushes,
                )
            })

    @Test
    fun `a room frame the broker refuses leaves no publication behind`() {
        assertNothingLeftBehind(StompSendEvent("/topic/game/g1/presence", mapOf("wo" to true)))
    }

    @Test
    fun `a player's own frame the broker refuses leaves no publication behind`() {
        assertNothingLeftBehind(StompSendToUserEvent("7", "/matchmaking", mapOf("phase" to "PROPOSED")))
    }

    private fun assertNothingLeftBehind(event: Any) {
        runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)

            // Outside a transaction, as matchmaking and the presence paths publish.
            val thrown = catchThrowable { context.publishEvent(event) }

            assertThat(outbox.created).`as`("Modulith recorded the publication").hasSize(1)
            assertThat(outbox.findIncompletePublications())
                .`as`("incomplete publications, for the next boot to replay (publishing threw %s)", thrown)
                .isEmpty()
            assertThat(thrown).isNull()
            assertThat(broker.dropped()).isEqualTo(1.0)
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class Outbox {
        @Bean
        fun eventPublicationRepository() = InMemoryOutbox()

        /** The registry marks a publication complete in a transaction of its own; there is nothing to commit here. */
        @Bean
        fun transactionManager(): PlatformTransactionManager =
            object : AbstractPlatformTransactionManager() {
                override fun doGetTransaction(): Any = Any()

                override fun doBegin(
                    transaction: Any,
                    definition: TransactionDefinition,
                ) = Unit

                override fun doCommit(status: DefaultTransactionStatus) = Unit

                override fun doRollback(status: DefaultTransactionStatus) = Unit
            }
    }

    /** Modulith's outbox, in memory: what it wrote, and what it marked done. */
    class InMemoryOutbox : EventPublicationRepository {
        val created = CopyOnWriteArrayList<TargetEventPublication>()
        private val completed = mutableSetOf<UUID>()

        override fun create(publication: TargetEventPublication): TargetEventPublication = publication.also { created.add(it) }

        override fun markCompleted(
            publication: TargetEventPublication,
            completionDate: Instant,
        ) {
            completed.add(publication.identifier)
        }

        override fun markCompleted(
            event: Any,
            identifier: PublicationTargetIdentifier,
            completionDate: Instant,
        ) {
            created.filter { it.isAssociatedWith(event, identifier) }.forEach { completed.add(it.identifier) }
        }

        override fun markCompleted(
            identifier: UUID,
            completionDate: Instant,
        ) {
            completed.add(identifier)
        }

        override fun findIncompletePublications(): List<TargetEventPublication> = created.filterNot { it.identifier in completed }

        override fun findIncompletePublicationsPublishedBefore(instant: Instant): List<TargetEventPublication> =
            findIncompletePublications().filter { it.publicationDate.isBefore(instant) }

        override fun findIncompletePublicationsByEventAndTargetIdentifier(
            event: Any,
            targetIdentifier: PublicationTargetIdentifier,
        ): Optional<TargetEventPublication> =
            Optional.ofNullable(findIncompletePublications().firstOrNull { it.isAssociatedWith(event, targetIdentifier) })

        override fun deletePublications(identifiers: List<UUID>) {
            created.removeIf { it.identifier in identifiers }
        }

        override fun deleteCompletedPublications() {
            created.removeIf { it.identifier in completed }
        }

        override fun deleteCompletedPublicationsBefore(instant: Instant) {
            created.removeIf { it.identifier in completed && it.publicationDate.isBefore(instant) }
        }
    }
}
