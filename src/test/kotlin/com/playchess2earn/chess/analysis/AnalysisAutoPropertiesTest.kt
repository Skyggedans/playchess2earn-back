package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * Pins the automatic pass's defaults.
 *
 * These decide how much engine time the platform spends and which games ever
 * get looked at, so changing one should mean editing a test that says so —
 * the same reason `TribunalCaseTypeTest` pins sentencing.
 */
class AnalysisAutoPropertiesTest {
    private val props = AnalysisAutoProperties()

    @Test
    fun `the pass is on, and covers staked classic games long enough to judge`() {
        assertThat(props.enabled).isTrue()
        assertThat(props.stakedOnly).isTrue()
        assertThat(props.minPlies).isEqualTo(10)
        assertThat(props.variants).containsExactly(GameVariant.CLASSIC)
    }

    @Test
    fun `classic and crazyhouse positions may be rebuilt by replay, chess960 ones may not`() {
        // CHESS_960 starts from a shuffled back rank a fresh board would not
        // reproduce; widening this without handling it would silently analyse
        // the wrong positions. Crazyhouse replays its drops from their UCI, and
        // the hands follow from the moves (FenReplayTest, GameAnalysisInputsTest).
        assertThat(props.replayVariants).containsExactlyInAnyOrder(GameVariant.CLASSIC, GameVariant.CRAZY_HOUSE)
        assertThat(props.replayVariants).doesNotContain(GameVariant.CHESS_960)
    }

    @Test
    fun `retries are bounded in count and spaced in time`() {
        assertThat(props.maxAttempts).isEqualTo(3)
        assertThat(props.retryAfter).isEqualTo(Duration.ofHours(1))
    }

    @Test
    fun `the sweep runs often and takes small bites`() {
        // The engine pool, not this queue, is the throughput ceiling: one game
        // occupies one engine for its whole analysis. A large batch would not go
        // faster, it would only queue deeper.
        assertThat(props.sweepRate).isEqualTo(Duration.ofMinutes(15))
        assertThat(props.sweepBatch).isEqualTo(20)
        assertThat(props.backfillWindow).isEqualTo(Duration.ofDays(30))
    }
}
