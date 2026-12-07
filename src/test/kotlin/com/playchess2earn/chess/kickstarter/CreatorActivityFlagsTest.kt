package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CreatorActivityFlagsTest {
    @Test
    fun `a high share of dropped pledges is flagged`() {
        val flags = CreatorActivityFlags.of(clicks = 100, subscriptions = 5, results = listOf(TagResult("q", pledges = 10, amountCents = 10_000, droppedPledges = 4)))

        assertThat(flags).contains(CreatorActivityFlag.HIGH_DROPPED_SHARE)
    }

    @Test
    fun `many minimum tier pledges are flagged`() {
        val flags = CreatorActivityFlags.of(clicks = 100, subscriptions = 5, results = listOf(TagResult("q", pledges = 10, amountCents = 10_000, minTierPledges = 7)))

        assertThat(flags).contains(CreatorActivityFlag.MOSTLY_MINIMUM_PLEDGES)
    }

    @Test
    fun `many clicks that led to nothing are flagged`() {
        assertThat(CreatorActivityFlags.of(clicks = 500, subscriptions = 0, results = emptyList()))
            .containsExactly(CreatorActivityFlag.CLICKS_WITHOUT_CONVERSION)
    }

    @Test
    fun `an ordinary creator raises no flag, and a small sample never does`() {
        assertThat(CreatorActivityFlags.of(clicks = 300, subscriptions = 12, results = listOf(TagResult("q", pledges = 20, amountCents = 90_000, droppedPledges = 1, minTierPledges = 3))))
            .isEmpty()
        assertThat(CreatorActivityFlags.of(clicks = 3, subscriptions = 0, results = listOf(TagResult("q", pledges = 2, amountCents = 100, droppedPledges = 1, minTierPledges = 2))))
            .isEmpty()
    }
}
