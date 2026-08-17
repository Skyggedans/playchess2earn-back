package com.playchess2earn.chess.tribunal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The sentence CHAT_ABUSE has always published, now that something carries it
 * out.
 *
 * Deliberately brittle, like `TribunalCaseTypeTest`: changing what the platform
 * does to somebody should require editing a test that says so out loud.
 */
class TribunalMuteSentenceTest {
    @Test
    fun `CHAT_ABUSE mutes for the seven days its penalty summary advertises`() {
        assertThat(TribunalCaseType.CHAT_ABUSE.chatMuteDays).isEqualTo(7)
        assertThat(TribunalCaseType.CHAT_ABUSE.penaltySummary).contains("7-day chat mute")
    }

    @Test
    fun `no other case type mutes`() {
        // A mute is for what somebody said. Sandbagging and win-trading are not
        // things somebody said, and both carry their own, harsher sanctions.
        val muting = TribunalCaseType.entries.filter { it.chatMuteDays != null }

        assertThat(muting).containsExactly(TribunalCaseType.CHAT_ABUSE)
    }

    @Test
    fun `CHAT_ABUSE still does not lock the account`() {
        // Being rude does not stop you playing. If this ever changes it is a
        // product decision, not a refactor.
        assertThat(TribunalCaseType.CHAT_ABUSE.lockPolicy).isEqualTo(TribunalLockPolicy.NONE)
    }

    @Test
    fun `every muting type states a positive term`() {
        assertThat(TribunalCaseType.entries.mapNotNull { it.chatMuteDays }).allMatch { it > 0 }
    }
}
