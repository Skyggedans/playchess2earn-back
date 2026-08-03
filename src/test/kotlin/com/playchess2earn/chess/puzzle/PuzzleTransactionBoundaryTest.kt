package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.transaction.annotation.Transactional
import kotlin.reflect.KVisibility
import kotlin.reflect.full.findAnnotation
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.javaMethod

/**
 * Guards the transaction boundary the puzzle read paths depend on.
 *
 * `spring.jpa.open-in-view` is **false**, so a Hibernate session exists only
 * inside a `@Transactional` boundary. Every association in this module is
 * `@ManyToOne(fetch = LAZY)`, so a read method without a transaction throws
 * `LazyInitializationException` — a 500 — the moment it touches
 * `player.user.nickname` or `attempt.puzzle.fen`.
 *
 * That is not hypothetical: `GET /puzzles/sessions/{id}` shipped without it and
 * failed on the first request a client made.
 *
 * Asserting the annotation rather than the behaviour is deliberate. Reproducing
 * a detached proxy needs a real persistence context, and this module's tests are
 * plain unit tests with no Spring context; an "every public method is
 * transactional" rule is total, cheap, and — unlike a test of one method — also
 * fails when somebody adds a *new* read method and forgets.
 */
class PuzzleTransactionBoundaryTest {
    @Test
    fun everyPublicReadOnPuzzleQueryServiceRunsInsideATransaction() {
        val missing = publicMethodsWithoutTransaction(PuzzleQueryService::class)

        assertThat(missing)
            .describedAs(
                "public PuzzleQueryService methods with no @Transactional. open-in-view is off, " +
                    "so these throw LazyInitializationException on the first lazy dereference",
            ).isEmpty()
    }

    @Test
    fun puzzleReadsDeclareThemselvesReadOnly() {
        // A read path that opens a writable transaction lets Hibernate flush
        // dirty state it was only ever supposed to look at.
        val writable =
            PuzzleQueryService::class
                .memberFunctions
                .filter { it.visibility == KVisibility.PUBLIC && it.javaMethod?.declaringClass == PuzzleQueryService::class.java }
                .filter { it.findAnnotation<Transactional>()?.readOnly == false }
                .map { it.name }

        assertThat(writable).isEmpty()
    }

    @Test
    fun theSnapshotBroadcastRunsInsideATransactionToo() {
        // Pushed from the websocket subscribe listener on an @Async thread, which
        // has no ambient transaction of its own, and it reads every player's
        // nickname and avatar.
        val snapshot =
            PuzzleQueryService::class
                .memberFunctions
                .single { it.name == "publishSessionSnapshot" }

        assertThat(snapshot.findAnnotation<Transactional>())
            .describedAs("publishSessionSnapshot is called from an @Async websocket listener")
            .isNotNull()
    }

    private fun publicMethodsWithoutTransaction(type: kotlin.reflect.KClass<*>): List<String> =
        type.memberFunctions
            .filter { it.visibility == KVisibility.PUBLIC }
            // Skip equals/hashCode/toString inherited from Any.
            .filter { it.javaMethod?.declaringClass == type.java }
            .filter { it.findAnnotation<Transactional>() == null }
            .map { it.name }
            .sorted()
}
