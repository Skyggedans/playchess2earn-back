package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Pins the detector's thresholds.
 *
 * These decide whether a real person loses their account and their money, so
 * changing one has to mean editing a test that says so — the same reason
 * `TribunalCaseTypeTest` pins sentencing. Some of what follows is not a
 * preference but a structural invariant: break it and a single metric could flag
 * somebody on its own.
 */
class FairPlayPropertiesTest {
    private val props = FairPlayProperties()

    @Test
    fun `no single signal can flag anyone`() {
        // The load-bearing invariant of the whole design. The heaviest one metric
        // can ever contribute is below the floor a game must clear, which is
        // below the score a run of games must reach — so a case always needs at
        // least two independent signal families to agree, and then several games.
        val heaviestSignal =
            listOf(
                props.fusion.weightTiming,
                props.fusion.weightMatch,
                props.fusion.weightConsistency,
                props.fusion.weightBaseline,
            ).max()

        assertThat(heaviestSignal).isLessThan(props.autodetect.perGameRiskFloor)
        assertThat(props.autodetect.perGameRiskFloor).isLessThan(props.autodetect.openCaseRisk)
    }

    @Test
    fun `the fusion weights are a full distribution`() {
        val total =
            props.fusion.weightTiming +
                props.fusion.weightMatch +
                props.fusion.weightConsistency +
                props.fusion.weightBaseline

        assertThat(total).isEqualTo(1.0)
    }

    @Test
    fun `match rate carries the most weight and consistency the least`() {
        // Deliberate: first-line agreement on hard positions is what every
        // serious anti-cheat rests on, and phase flatness is statistically thin
        // at ordinary game lengths.
        assertThat(props.fusion.weightMatch).isEqualTo(0.35)
        assertThat(props.fusion.weightTiming).isEqualTo(0.30)
        assertThat(props.fusion.weightBaseline).isEqualTo(0.20)
        assertThat(props.fusion.weightConsistency).isEqualTo(0.15)
    }

    @Test
    fun `a score needs corroboration and a real sample behind it`() {
        assertThat(props.minSignals).isEqualTo(3)
        assertThat(props.minScoredPlies).isEqualTo(20)
    }

    @Test
    fun `a case needs a sustained run, not one bad night`() {
        assertThat(props.autodetect.windowGames).isEqualTo(6)
        assertThat(props.autodetect.minScoredGames).isEqualTo(4)
        assertThat(props.autodetect.sustainedGames).isEqualTo(3)
        assertThat(props.autodetect.dropHighest).isTrue()
        assertThat(props.autodetect.minScoredGames).isLessThanOrEqualTo(props.autodetect.windowGames)
    }

    @Test
    fun `scores from different engines are never averaged together`() {
        // An engine upgrade shifts every match rate at once; mixing the two sides
        // of one looks exactly like a player who suddenly improved.
        assertThat(props.autodetect.requireUniformEngine).isTrue()
    }

    @Test
    fun `timing is only scored where the position sets the pace`() {
        assertThat(props.timing.speeds)
            .containsExactly(Speed.RAPID, Speed.CLASSICAL, Speed.CORRESPONDENCE)
            .doesNotContain(Speed.BULLET, Speed.BLITZ)
    }

    @Test
    fun `match rate demands a real sample of hard positions`() {
        assertThat(props.match.minCriticalPlies).isEqualTo(12)
        assertThat(props.match.cpLossTolerance).isEqualTo(10)
        assertThat(props.match.matchFloor).isLessThan(props.match.matchCeiling)
    }

    @Test
    fun `the self-baseline demands a real history`() {
        assertThat(props.baseline.minGames).isEqualTo(8)
        assertThat(props.baseline.minSd).isGreaterThan(0.0)
    }

    @Test
    fun `a recorded game is a discount, and a small one`() {
        assertThat(props.context.recordedDelta).isLessThan(0.0)
        assertThat(props.context.minWeight).isLessThan(1.0)
        assertThat(props.context.maxWeight).isGreaterThan(1.0)
    }

    @Test
    fun `the difficulty gates rule out what is not a decision`() {
        assertThat(props.difficulty.obviousThreshold).isLessThan(props.difficulty.criticalThreshold)
        assertThat(props.difficulty.bookPlies).isEqualTo(16)
    }

    @Test
    fun `scoring covers staked classic games, and starts at model version one`() {
        assertThat(props.enabled).isTrue()
        assertThat(props.stakedOnly).isTrue()
        assertThat(props.variants).containsExactly(GameVariant.CLASSIC)
        assertThat(props.modelVersion).isEqualTo(1)
    }
}
