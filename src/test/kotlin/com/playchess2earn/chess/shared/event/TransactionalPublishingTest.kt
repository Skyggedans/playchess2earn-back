package com.playchess2earn.chess.shared.event

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * An event a module listener hears is published inside a transaction
 * (EG-547).
 *
 * `@ApplicationModuleListener` is a `@TransactionalEventListener` without
 * `fallbackExecution`. Published with no transaction running, Spring skips it
 * ("No transaction is active - skipping") while Modulith has already stored
 * the publication, so the listener runs only when the resubmission job picks
 * the row up (EG-510): five minutes or more later, and until EG-510 at the
 * next boot. The "your move" nudge of a correspondence game and both
 * responsible-play notices went that way. Publishing inside the transaction
 * that makes the event true also makes the two one: either both commit, or
 * neither.
 *
 * See [TransactionalPublishing] for how a publishing site is found and judged.
 */
class TransactionalPublishingTest {
    @Test
    fun `every event a module listener hears is published inside a transaction`() {
        assertThat(TransactionalPublishing(production).outsideTransaction())
            .`as`("events a module listener hears, published where no transaction runs: publish them inside the one that makes them true")
            .isEmpty()
    }

    @Test
    fun `an event a module listener hears is published where it is built`() {
        // Built in one method and published by another, it is invisible to
        // the check above.
        assertThat(TransactionalPublishing(production).buildersThatDoNotPublish).isEmpty()
    }

    @Test
    fun `the check reaches the production publishers it polices`() {
        // A guard that matches nothing passes on anything.
        val publishing = TransactionalPublishing(production)

        assertThat(publishing.events.map { it.simpleName })
            .contains("YourMoveEvent", "ResponsibleLimitRaiseAppliedEvent", "ResponsibleBreakEndedEvent", "GameStakeSettledEvent")
        assertThat(publishing.sites).hasSizeGreaterThan(30)
    }

    @Test
    fun `the check tells a transactional publisher from one that is not`() {
        val publishing = TransactionalPublishing(fixtures)

        assertThat(publishing.events.map { it.simpleName }).containsExactlyInAnyOrder("Nudged", "Settled")
        assertThat(publishing.outsideTransaction()).containsExactlyInAnyOrder(
            "Nudged: ScheduledPublisher.nudge",
            "Nudged: TransactionalPublisher.detached",
            "Nudged: HelperPublisher.afterwards -> HelperPublisher.announce",
        )
    }

    private companion object {
        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")

        val fixtures: JavaClasses =
            ClassFileImporter().importPackages("com.playchess2earn.chess.shared.event.txboundary")
    }
}
