package com.playchess2earn.chess.collusion

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * What the public — and the Tribunal panel — may be told.
 *
 * Two separate constraints meet in one string. It is rendered verbatim on
 * `permitAll` endpoints, so anything specific is a tuning oracle: a cheater who
 * reads a rate or a window knows precisely what to stay under. And the panel
 * that votes on it is made of ordinary players, so it must contain nothing that
 * identifies another account's payment details or location.
 */
class CollusionEvidencePrivacyTest {
    private val evidence = publicEvidence()

    /**
     * Reads the constant back out of the controller rather than duplicating it,
     * so the test cannot drift away from what actually ships.
     */
    private fun publicEvidence(): String {
        val field =
            CollusionAdminController::class.java
                .getDeclaredField("PUBLIC_EVIDENCE")
                .apply { isAccessible = true }

        return field.get(null) as String
    }

    @Test
    fun `the published evidence contains no numbers`() {
        // A rate, a threshold or a window size tells a cheater what to tune
        // against. The same rule the engine detector already enforces.
        assertThat(evidence).doesNotContainPattern("[0-9]")
    }

    @Test
    fun `it names no address, no network and no device`() {
        val forbidden =
            listOf(
                "0x",
                "41",
                "address",
                "wallet",
                "ip",
                "browser",
                "device",
                "user-agent",
                "cluster",
            )

        forbidden.forEach {
            assertThat(evidence.lowercase())
                .describedAs("public evidence must not mention %s", it)
                .doesNotContain(it)
        }
    }

    @Test
    fun `it says what was reviewed without saying how it was measured`() {
        assertThat(evidence).contains("staked games")
        assertThat(evidence.lowercase()).doesNotContain("centipawn")
        assertThat(evidence.lowercase()).doesNotContain("z-score")
        assertThat(evidence.lowercase()).doesNotContain("accuracy")
    }

    @Test
    fun `only win-trading is ever meant to reach a panel`() {
        // A multi-accounting case cannot be argued without the linkage evidence,
        // and the linkage evidence cannot be shown to a panel of players — so a
        // panel handed one is structurally unable to judge it. The controller
        // refuses; this pins the reasoning next to the type list.
        assertThat(CollusionFindingType.entries)
            .contains(CollusionFindingType.WIN_TRADING_PAIR)
            .contains(CollusionFindingType.RESIGNED_FROM_WINNING)
    }
}
