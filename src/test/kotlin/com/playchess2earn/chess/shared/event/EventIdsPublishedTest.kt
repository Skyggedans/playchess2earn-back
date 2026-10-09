package com.playchess2earn.chess.shared.event

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Every publisher fills in the ids its listeners key a delivery by (EG-544,
 * EG-546).
 *
 * The ids are nullable with a default, so a publication stored before they
 * existed still reads. The default is for those alone: a publisher that leaves
 * one out compiles, and its notices are delivered again on every repeat (the
 * listener sees what looks like an old publication), or its room event is
 * judged by the board alone. Kotlin builds such a call through the synthetic
 * constructor that fills the defaults in, so it shows in the bytecode.
 */
class EventIdsPublishedTest {
    @Test
    fun `no publisher leaves an event's id to its default`() {
        val defaulted =
            production
                .filter { it.name in KEYED.map(Class<*>::getName) }
                .flatMap { event -> event.constructors.filter { it.rawParameterTypes.any { type -> type.name == MARKER } } }
                .flatMap { it.callsOfSelf }
                .filterNot { it.originOwner.name.startsWith(it.targetOwner.name) }
                .map { "${it.originOwner.simpleName}.${it.origin.name} builds ${it.targetOwner.simpleName} with its defaults" }

        assertThat(defaulted).isEmpty()
    }

    @Test
    fun `the check sees the publishers it polices`() {
        // A check that matches nothing passes on anything.
        val built =
            production
                .filter { it.name in KEYED.map(Class<*>::getName) }
                .flatMap { event -> event.constructors.flatMap { it.callsOfSelf } }
                .filterNot { it.originOwner.name.startsWith(it.targetOwner.name) }
                .map { it.targetOwner.simpleName }
                .toSet()

        assertThat(built).containsExactlyInAnyOrderElementsOf(KEYED.map { it.simpleName })
    }

    private companion object {
        const val MARKER = "kotlin.jvm.internal.DefaultConstructorMarker"

        val KEYED =
            listOf(
                CreateLiveKitRoomEvent::class.java,
                DeleteLiveKitRoomEvent::class.java,
                YourMoveEvent::class.java,
                GameStakeSettledEvent::class.java,
                DepositCreditedEvent::class.java,
                KycDecidedEvent::class.java,
                AutoWithdrawalPausedEvent::class.java,
                ResponsibleLimitRaiseAppliedEvent::class.java,
                ResponsibleBreakEndedEvent::class.java,
                SponsorMemberInvitedEvent::class.java,
                FriendshipRequestedEvent::class.java,
                FriendshipRequestAcceptedEvent::class.java,
                FriendshipRequestDeclinedEvent::class.java,
                FriendshipRemovedEvent::class.java,
                FollowedEvent::class.java,
            )

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
