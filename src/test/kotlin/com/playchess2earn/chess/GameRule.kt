package com.playchess2earn.chess

import org.junit.jupiter.api.Tag

/** The JUnit tag every contract test carries; `./gradlew gameRulesTest` runs exactly these. */
const val GAME_RULES_TAG = "game-rules"

/**
 * Marks the test that pins one rule of `docs/game-rules.md`.
 *
 * The contract is the document; this annotation is the document's pointer
 * back into the suite. It sits next to `@Test` (or `@ParameterizedTest`) on
 * an existing method — the test does not move and keeps its name — and
 * [GameRulesContractTest] holds the two in step: an id in the document with
 * no annotated test, or an annotated test the document does not name, is a
 * failing build. A redesign may extend a contract test; it may not delete
 * or weaken one without changing the rule's line in the same commit.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@Tag(GAME_RULES_TAG)
annotation class GameRule(
    /** `GR-<AREA>-<nn>`, as the document spells it. */
    val id: String,
)
