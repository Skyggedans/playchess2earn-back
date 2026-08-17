package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.fairplay.Statistics
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * What separates win-trading from two friends who play each other a lot.
 *
 * Friends produce every other symptom in this model: many boards, high
 * concentration, choosing each other by name, and often a lopsided score because
 * one of them is simply better. The only thing they do not produce is one player
 * whose quality collapses in exactly the games where the money moves.
 */
class WinTradingSignalTest {
    private val properties = CollusionProperties()
    private val signal = WinTradingSignal(properties)

    private fun metrics(
        boards: Int = 12,
        distinctGames: Int = 4,
        concentrationMin: Double? = 0.60,
        challengeShare: Double? = 0.80,
        resultZ: Double? = 3.0,
        throwZ: Double? = 2.5,
        netFlowRatio: Double? = null,
        linkWeight: Double? = null,
    ) = PairMetrics(
        lowId = 1L,
        highId = 2L,
        boards = boards,
        distinctGames = distinctGames,
        concentrationMin = concentrationMin,
        challengeShare = challengeShare,
        resultZ = resultZ,
        drawShare = 0.0,
        presumedDumperId = 2L,
        throwZ = throwZ,
        throwZLocal = null,
        acplInPair = 120,
        acplBaseline = 45,
        baselineRounds = 10,
        netFlowUsd = netFlowRatio?.let { BigDecimal("100") },
        netFlowRatio = netFlowRatio,
        linkWeight = linkWeight,
    )

    @Test
    fun `a pair with a collapsing loser qualifies`() {
        val outcome = signal.score(metrics())

        assertThat(outcome.qualifies).isTrue()
        assertThat(outcome.risk!!).isGreaterThanOrEqualTo(properties.pair.openCaseRisk)
        assertThat(outcome.reason).isNull()
    }

    @Test
    fun `without a play-quality baseline nothing qualifies, however bad it looks`() {
        // THE test. Everything else is at its worst and it still cannot qualify,
        // because without this term the model is describing a friendship.
        val outcome =
            signal.score(
                metrics(
                    boards = 60,
                    distinctGames = 30,
                    concentrationMin = 1.0,
                    challengeShare = 1.0,
                    resultZ = 8.0,
                    throwZ = null,
                ),
            )

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.risk).isNull()
        assertThat(outcome.reason).contains("baseline")
    }

    @Test
    fun `a weaker player losing at their usual quality does not qualify`() {
        // throwZ near zero: they lost because they are worse, not because they
        // played worse than themselves.
        val outcome = signal.score(metrics(throwZ = 0.1))

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.reason).contains("no worse here than they do elsewhere")
    }

    @Test
    fun `one marathon rematch session is not a pattern`() {
        // Twelve boards inside a single lobby row: one evening in which somebody
        // tilted, not a repeated arrangement.
        val outcome = signal.score(metrics(distinctGames = 1))

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.reason).contains("separate game")
    }

    @Test
    fun `too few boards is not enough to say anything`() {
        val outcome = signal.score(metrics(boards = properties.pair.minBoards - 1))

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.risk).isNull()
    }

    @Test
    fun `a result no more lopsided than chance does not qualify`() {
        val outcome = signal.score(metrics(resultZ = 0.5))

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.reason).contains("lopsided")
    }

    @Test
    fun `neither side concentrating on the other does not qualify`() {
        // Two busy players who happen to have met six times.
        val outcome = signal.score(metrics(concentrationMin = 0.02))

        assertThat(outcome.qualifies).isFalse()
        assertThat(outcome.reason).contains("concentrate")
    }

    @Test
    fun `a missing money signal is renormalised away, not counted as innocence`() {
        // With `money.enforce` off the ledger has no game rows at all. The score
        // must be computed from the terms that exist rather than averaging in a
        // zero for the one that does not.
        val withoutMoney = signal.score(metrics(netFlowRatio = null))
        val withMoney = signal.score(metrics(netFlowRatio = 0.9))

        assertThat(withoutMoney.risk).isNotNull()
        assertThat(withoutMoney.qualifies).isTrue()
        assertThat(withMoney.risk!!).isGreaterThan(withoutMoney.risk!!)
    }

    @Test
    fun `an account link raises the score without being able to carry it`() {
        val withoutLink = signal.score(metrics(linkWeight = null))
        val withLink = signal.score(metrics(linkWeight = 1.0))

        assertThat(withLink.risk!!).isGreaterThan(withoutLink.risk!!)
        assertThat(properties.pair.weightLink).isLessThan(properties.pair.weightThrow)
    }

    @Test
    fun `the result term uses a binomial z, so a short streak is weaker`() {
        // Same rate, different sample: six of six must not read like forty of
        // forty-eight. This mirrors how the engine detector scores match rate.
        val short = Statistics.binomialZ(6, 6, 0.5)!!
        val long = Statistics.binomialZ(48, 48, 0.5)!!

        assertThat(short).isLessThan(long)
    }

    @Test
    fun `play quality is the heaviest single term and cannot be outvoted by chance`() {
        assertThat(properties.pair.weightThrow)
            .isGreaterThan(properties.pair.weightAsymmetry)
            .isGreaterThan(properties.pair.weightConcentration)
            .isGreaterThan(properties.pair.weightSelection)
    }

    @Test
    fun `the shipped thresholds are what the design says they are`() {
        assertThat(properties.pair.minBoards).isEqualTo(6)
        assertThat(properties.pair.minDistinctGames).isEqualTo(2)
        assertThat(properties.pair.minThrowZ).isEqualTo(1.0)
        assertThat(properties.pair.openCaseRisk).isEqualTo(0.65)

        val total =
            properties.pair.weightThrow + properties.pair.weightAsymmetry +
                properties.pair.weightConcentration + properties.pair.weightMoney +
                properties.pair.weightSelection + properties.pair.weightLink +
                properties.pair.weightBoards

        assertThat(total).isEqualTo(1.0)
    }
}
