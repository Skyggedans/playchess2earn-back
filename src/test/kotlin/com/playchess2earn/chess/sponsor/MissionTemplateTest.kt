package com.playchess2earn.chess.sponsor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.reflect.full.memberProperties

/**
 * The fair-play guarantee, asserted rather than asserted-to.
 *
 * The design's board 3 names three missions that must never exist — "win a game
 * with the Scandinavian Defence", "win two games in a row", "finish in the top
 * ten". Each pays for what happens on the board, which turns a sponsor's budget
 * into pressure on rated play. These tests are what stops one arriving by
 * accident: not a review checklist, a build failure.
 */
class MissionTemplateTest {
    @Test
    fun `no mission in the catalog touches how the game is played`() {
        // There are only two integrity classes and a rated event accepts both,
        // so this reads as tautology today. It is not: the day somebody adds a
        // third, every template must be re-classified deliberately rather than
        // inheriting whatever the new value means.
        assertThat(MissionTemplate.entries)
            .allSatisfy({
                assertThat(it.integrity)
                    .isIn(MissionIntegrity.NON_PLAY, MissionIntegrity.OFF_BOARD)
            })
    }

    @Test
    fun `nothing a mission can read describes how well somebody played`() {
        // MissionSignal is the only input progress is ever computed from. If a
        // result-shaped field appears on it, a mission that pays for winning
        // becomes writable again — so the field list is pinned here, and adding
        // to it is a deliberate act with this test in the diff.
        val fields = MissionSignal::class.memberProperties.map { it.name }

        // `occurredAt` (EG-545) is when the thing happened, which decides a
        // per-day mission's period. A time says nothing about how well
        // anybody played.
        assertThat(fields).containsExactlyInAnyOrder("kind", "userId", "tournamentId", "value", "occurredAt")

        val forbidden = listOf(
            "place", "rank", "score", "points", "result", "won", "win", "outcome",
            "opening", "variant", "rating", "elo", "opponent", "colour", "color",
        )

        assertThat(fields).doesNotContainAnyElementsOf(forbidden)
    }

    @Test
    fun `no template is verified by the player's own word`() {
        // Every catalog entry settles on something the server saw. There is no
        // self-reported mission, which is what makes the whole thing payable.
        assertThat(MissionTemplate.entries)
            .allSatisfy({
                assertThat(it.verify).isIn(
                    MissionVerification.SERVER_EVENT,
                    MissionVerification.CONSENT_RECORD,
                    MissionVerification.REFERRAL_CHAIN,
                )
            })
    }

    @Test
    fun `every template names a signal, and every signal is listened to`() {
        // A template whose signal nobody publishes is a mission that can never
        // be completed — the kind of thing that ships and is discovered by a
        // brand rather than by us.
        assertThat(MissionTemplate.entries.map { it.source }.toSet())
            .isEqualTo(MissionSignalKind.entries.toSet())
    }

    @Test
    fun `an event-scoped template is exactly one that reads a tournament`() {
        val eventScoped = MissionTemplate.entries.filter { it.isEventScoped }

        assertThat(eventScoped).containsExactly(
            MissionTemplate.FINISH_EVENT,
            MissionTemplate.PLAY_GAMES,
            MissionTemplate.WATCH_MINUTES,
        )

        // A puzzle solved during no tournament at all still counts, so the
        // campaign-wide ones must not require an event.
        assertThat(MissionTemplate.entries.filterNot { it.isEventScoped })
            .allSatisfy({ assertThat(it.source).isNotEqualTo(MissionSignalKind.TOURNAMENT_FINISHED) })
    }

    @Test
    fun `finishing pays the same whatever place it was`() {
        // The one template closest to the line: it reads a tournament, and it
        // must read only that the player reached the end of it.
        val finish = MissionTemplate.FINISH_EVENT

        assertThat(finish.integrity).isEqualTo(MissionIntegrity.NON_PLAY)
        assertThat(finish.isThresholdSettable).isFalse()
        assertThat(finish.defaultThreshold).isEqualTo(1)
    }

    @Test
    fun `cash and codes can be handed out, a raffle and a badge cannot`() {
        // A raffle needs a draw that is fair and auditable, and a badge needs
        // TrophyKey to stop being a closed enum. Both stay in the column so it
        // does not have to change when they gain machinery, and both are
        // refused meanwhile — a reward type that silently pays nothing is worse
        // than one not offered.
        assertThat(MissionRewardType.entries.filter { it.isPayable })
            .containsExactlyInAnyOrder(MissionRewardType.CASH, MissionRewardType.PROMO_CODE)
    }

    @Test
    fun `only cash comes out of the campaign's money`() {
        // A code mission's ceiling is its pool. If it consumed budget too it
        // would reserve escrow it can never pay, and the campaign would settle
        // a fee on money nobody spent.
        assertThat(MissionRewardType.entries.filter { it.consumesBudget })
            .containsExactly(MissionRewardType.CASH)
    }

    @Test
    fun `only the quiz carries copy somebody has to read`() {
        // It is the one template whose content a sponsor writes. Everything
        // else it buys is a number, and a number needs no reviewer.
        assertThat(MissionTemplate.entries.filter { it.needsReview })
            .containsExactly(MissionTemplate.BRAND_QUIZ)
    }

    @Test
    fun `watching is non-play, because it is not playing`() {
        // The Audience category is the one closest to the board without being
        // on it: a spectator affects no game. If this ever became OFF_BOARD or
        // anything else, the classification stopped being thought about.
        assertThat(MissionTemplate.WATCH_MINUTES.integrity).isEqualTo(MissionIntegrity.NON_PLAY)
        assertThat(MissionTemplate.WATCH_MINUTES.isThresholdSettable).isTrue()
    }

    @Test
    fun `the only mission that moves personal data says so in how it verifies`() {
        // CONSENT_RECORD is not decoration: it is what tells the claim path
        // that a row in sponsor_consents — not a server event — is the evidence.
        assertThat(MissionTemplate.NEWSLETTER_OPT_IN.verify)
            .isEqualTo(MissionVerification.CONSENT_RECORD)

        assertThat(MissionTemplate.entries.filter { it.verify == MissionVerification.CONSENT_RECORD })
            .containsExactly(MissionTemplate.NEWSLETTER_OPT_IN)
    }
}
