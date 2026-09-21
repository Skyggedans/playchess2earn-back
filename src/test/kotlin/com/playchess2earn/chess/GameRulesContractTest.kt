package com.playchess2earn.chess

import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.importer.ClassFileImporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `docs/game-rules.md` and the tests it names are one thing seen twice; this
 * test is what makes them one thing.
 *
 * Each contract row names a rule id and, in the Backend column, the
 * `Class#method` that pins it. Each pinning test carries `@GameRule(id)`.
 * Here the two are read side by side — the document as text, the tests as
 * bytecode (ArchUnit, already on the classpath under Modulith's
 * `ModularityTests`; the import includes test classes, so a backtick method
 * name and its annotation come out without a reflection scanner) — and any
 * disagreement names the id and what to do about it. The frontend column is
 * the other repository's business: its own contract test reads the same ids.
 */
@Tag(GAME_RULES_TAG)
class GameRulesContractTest {
    private data class Row(
        val id: String,
        val rule: String,
        val backendTest: String?,
    )

    @Test
    fun `the contract is there and is not empty`() {
        // A guard that quietly matches nothing is worse than no guard: an
        // empty document and no annotations would agree perfectly.
        assertThat(File(DOCUMENT)).withFailMessage("%s is the game-rules contract and it is missing", DOCUMENT).exists()
        assertThat(rows).withFailMessage("%s has no contract rows (| GR-… | … |)", DOCUMENT).isNotEmpty()
        assertThat(annotated).withFailMessage("no test carries @GameRule").isNotEmpty()
    }

    @Test
    fun `every rule the document pins to a backend test is carried by exactly that test`() {
        val byId = annotated.associateBy { it.id }
        val problems =
            rows
                .filter { it.backendTest != null }
                .mapNotNull { row ->
                    val method = byId[row.id]

                    when {
                        method == null -> {
                            "${row.id} is in $DOCUMENT but no test carries @GameRule(\"${row.id}\") — " +
                                "annotate ${row.backendTest} or drop the row"
                        }

                        method.reference != row.backendTest -> {
                            "${row.id} is pinned to `${row.backendTest}` in $DOCUMENT but @GameRule(\"${row.id}\") " +
                                "is on `${method.reference}` — one of them moved; change the other in the same commit"
                        }

                        else -> {
                            null
                        }
                    }
                }

        assertThat(problems).isEmpty()
    }

    @Test
    fun `every annotated test is a rule in the document`() {
        val documented = rows.filter { it.backendTest != null }.map { it.id }.toSet()
        val problems =
            annotated
                .filterNot { it.id in documented }
                .map { "${it.id} is on `${it.reference}` but not in $DOCUMENT — add the row (id, rule, `${it.reference}`)" }

        assertThat(problems).isEmpty()
    }

    @Test
    fun `an id names one rule and one test`() {
        val duplicateRows = rows.groupBy { it.id }.filterValues { it.size > 1 }.keys
        val duplicateAnnotations =
            annotated
                .groupBy { it.id }
                .filterValues { it.size > 1 }
                .map { (id, methods) -> "$id is on ${methods.map { it.reference }}" }

        assertThat(duplicateRows).withFailMessage("ids listed twice in $DOCUMENT: %s", duplicateRows).isEmpty()
        assertThat(duplicateAnnotations).withFailMessage("ids on more than one test: %s", duplicateAnnotations).isEmpty()
    }

    @Test
    fun `every row states its rule`() {
        val blank = rows.filter { it.rule.isBlank() }.map { it.id }

        assertThat(blank).withFailMessage("rows with no rule text in $DOCUMENT: %s", blank).isEmpty()
    }

    private class Annotated(
        val id: String,
        method: JavaMethod,
    ) {
        val reference = "${method.owner.simpleName}#${method.name}"
    }

    companion object {
        private const val DOCUMENT = "docs/game-rules.md"
        private const val EMPTY_CELL = "—"
        private val ROW = Regex("""^\|\s*(GR-[A-Z]+-\d+)\s*\|(.*)\|\s*$""")

        private val rows: List<Row> by lazy {
            val file = File(DOCUMENT)

            if (!file.exists()) {
                emptyList()
            } else {
                file.readLines().mapNotNull { line ->
                    ROW.matchEntire(line)?.let { match ->
                        val cells = match.groupValues[2].split('|').map { it.trim() }

                        Row(
                            id = match.groupValues[1],
                            rule = cells.getOrElse(0) { "" },
                            backendTest = cells.getOrNull(1)?.takeUnless { it.isEmpty() || it == EMPTY_CELL },
                        )
                    }
                }
            }
        }

        private val annotated: List<Annotated> by lazy {
            ClassFileImporter()
                .importPackages("com.playchess2earn.chess")
                .flatMap { it.methods }
                .filter { it.isAnnotatedWith(GameRule::class.java) }
                .map { Annotated(it.getAnnotationOfType(GameRule::class.java).id, it) }
        }
    }
}
