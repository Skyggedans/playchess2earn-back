package com.playchess2earn.chess.sponsor

import com.fasterxml.jackson.databind.JsonNode
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The mission catalog on the wire (EG-599): what each template listens to,
 * what it pays in, and how often one player can collect.
 *
 * The showcase draws a row per template from these three fields without
 * knowing the enum, so they are pinned as the strings the client reads.
 * `/brands/mission-templates` and `/sponsors/mission-templates` both serve
 * this list, so the one test covers both.
 */
class MissionCatalogTest {
    private val wire = JacksonMapper().mapper()

    private val catalog = MissionCatalog(SponsorProperties())

    private fun templates(): Map<String, JsonNode> =
        wire
            .readTree(wire.writeValueAsString(catalog.templates()))
            .associateBy { it["template"].asText() }

    @Test
    fun `every template names the server-side counter it listens to`() {
        val trigger = templates().mapValues { it.value["trigger"]?.asText() }

        assertThat(trigger).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "FINISH_EVENT" to "TOURNAMENT_FINISHED",
                "PLAY_GAMES" to "TOURNAMENT_FINISHED",
                "SOLVE_PUZZLE" to "PUZZLE_SOLVED",
                "PUZZLE_STREAK" to "PUZZLE_STREAK",
                "BRING_A_FRIEND" to "REFERRAL_ACTIVATED",
                "WATCH_MINUTES" to "SPECTATE_MINUTES",
                "BRAND_QUIZ" to "QUIZ_PASSED",
                "NEWSLETTER_OPT_IN" to "CONSENT_GRANTED",
            ),
        )
    }

    @Test
    fun `the brand quiz pays a promo code and every other template pays cash`() {
        val reward = templates().mapValues { it.value["reward"]?.asText() }

        assertThat(reward).containsEntry("BRAND_QUIZ", "PROMO_CODE")
        assertThat(reward.filterKeys { it != "BRAND_QUIZ" }).isNotEmpty.allSatisfy { _, paid ->
            assertThat(paid).isEqualTo("CASH")
        }
    }

    @Test
    fun `a player collects each mission once unless the brand sets another cap`() {
        // One is the default a brand gets when it buys a mission without
        // choosing; the cap itself is the brand's call, never the template's.
        assertThat(templates().values).hasSize(MissionTemplate.entries.size).allSatisfy({
            assertThat(it["capPerPlayer"]?.isInt).isTrue()
            assertThat(it["capPerPlayer"].asInt()).isEqualTo(1)
        })
    }
}
