package com.playchess2earn.chess.shared.event

import org.springframework.modulith.events.core.EventPublicationRepository
import org.springframework.modulith.events.core.PublicationTargetIdentifier
import org.springframework.modulith.events.core.TargetEventPublication
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.AbstractPlatformTransactionManager
import org.springframework.transaction.support.DefaultTransactionStatus
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Modulith's outbox, in memory: what it wrote, and what it marked done.
 *
 * Marked done from every pool thread at once, as the JDBC outbox is: a plain
 * set lost completions when an arena opening's listeners finished together.
 */
class InMemoryOutbox : EventPublicationRepository {
    val created = CopyOnWriteArrayList<TargetEventPublication>()
    private val completed = ConcurrentHashMap.newKeySet<UUID>()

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

/** The registry marks a publication complete in a transaction of its own; there is nothing to commit here. */
class NoTransactions : AbstractPlatformTransactionManager() {
    override fun doGetTransaction(): Any = Any()

    override fun doBegin(
        transaction: Any,
        definition: TransactionDefinition,
    ) = Unit

    override fun doCommit(status: DefaultTransactionStatus) = Unit

    override fun doRollback(status: DefaultTransactionStatus) = Unit
}
