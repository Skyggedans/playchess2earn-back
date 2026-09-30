package com.playchess2earn.chess

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameService
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.regex.Pattern

/**
 * A `games` row is written in exactly two ways: `GameService.saveGame`, or a
 * targeted `@Modifying` query on `GameRepository`. Nothing else.
 *
 * `Game` is an immutable snapshot that is copied and merged back whole. Two
 * incidents came from writing it any other way: the analysis service merged a
 * loaded snapshot over a board that had moved and lost the move (44b8ce3), and a
 * copy computed for a score was thrown away inside `also {}` (b2cf112 — that one
 * is now a compile error, see the return-value checker in build.gradle.kts).
 * `saveGame` is the funnel every write must pass through because it is where the
 * games_cache `@CachePut`, the flush, the round sync and the post-conclusion
 * credits live; a `repository.save` elsewhere bypasses all of them silently.
 *
 * Checked on bytecode with ArchUnit (already on the classpath: it is the engine
 * under Spring Modulith's `ModularityTests`), so a call inside a lambda or an
 * inlined block counts, and Kotlin syntax drift cannot hide one. One thing it
 * cannot see, by design: the cascade in `saveGame`'s merge that carries the
 * snapshot's child rows along with it. The move side data that cascade used
 * to overwrite (evaluation, video offset) is not updatable through `GameMove`
 * any more, and its two writers use targeted updates instead of editing
 * managed rows (EG-457).
 */
class GameAggregateWriteBoundaryTest {
    @Test
    fun `no production class hands a Game to the repository`() {
        noClasses()
            .should()
            .callMethod(GameRepository::class.java, "save", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAndFlush", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAll", Iterable::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAllAndFlush", Iterable::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "delete", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "deleteById", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "deleteAll")
            .orShould()
            .callMethod(GameRepository::class.java, "flush")
            .because(
                "a Game row is written by GameService.saveGame (games_cache @CachePut, flush, round sync) " +
                    "or by a targeted @Modifying query on GameRepository; a save of a loaded snapshot " +
                    "overwrote committed columns (44b8ce3)",
            )
            .check(production)
    }

    @Test
    fun `only GameService holds the EntityManager`() {
        // Covers a persist/merge of a Game through anyone else's EntityManager.
        // GameService's nested and synthetic classes (Companion, the outcome data
        // classes, inlined lambdas) are part of it and stay allowed.
        noClasses()
            .that()
            .haveNameNotMatching(Pattern.quote(GameService::class.java.name) + "(\\$.*)?")
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName(EntityManager::class.java.name)
            .because("persist/merge of a Game happens in GameService.saveGame and nowhere else")
            .check(production)
    }

    @Test
    fun `the scan actually reaches the one allowed writer`() {
        // A guard that quietly matches nothing is worse than no guard: an ArchUnit
        // rule passes on an empty import, so pin that the import holds the writer
        // and that the writer really does persist and merge.
        classes()
            .that()
            .haveFullyQualifiedName(GameService::class.java.name)
            .should()
            .callMethod(EntityManager::class.java, "merge", Any::class.java)
            .andShould()
            .callMethod(EntityManager::class.java, "persist", Any::class.java)
            .check(production)

        assertThat(production.contain(GameAggregateWriteBoundaryTest::class.java)).isFalse()
    }

    @Test
    fun `a targeted Game update flushes before and clears after`() {
        // The escape hatch the rule above permits must not lose the entity edits
        // made before it, nor leave a snapshot in the context that a later merge
        // would write back over it — 44b8ce3 relied on both. Scoped to `update Game`
        // queries: a future targeted update of a child row next to lazy
        // associations must not be forced to clear.
        val gameUpdates =
            GameRepository::class.java.methods
                .filter { it.isAnnotationPresent(Modifying::class.java) }
                .filter { it.getAnnotation(Query::class.java)?.value?.trimStart()?.startsWith("update Game ") == true }

        assertThat(gameUpdates).hasSizeGreaterThanOrEqualTo(3)

        val offenders =
            gameUpdates
                .filterNot {
                    val modifying = it.getAnnotation(Modifying::class.java)

                    modifying.flushAutomatically && modifying.clearAutomatically
                }
                .map { it.name }

        assertThat(offenders)
            .`as`("a bulk UPDATE of games must flush pending edits first and drop the now-stale snapshots")
            .isEmpty()
    }

    private companion object {
        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
