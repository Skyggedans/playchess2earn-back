package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class FairPlayRiskServiceTest {
    private val repository = mock(FairPlayReportRepository::class.java)
    private val properties = FairPlayProperties()
    private val service = FairPlayRiskService(repository, properties, AntiCheatProperties())

    private fun report(
        gameId: String,
        risk: Double?,
        roundNumber: Int = 1,
        engineVersion: String = "sf-16",
        moveTimeMs: Int = 300,
        modelVersion: Int = properties.modelVersion,
        insufficient: Boolean = false,
    ) = FairPlayReport(
        gameId = gameId,
        roundNumber = roundNumber,
        side = GameSide.WHITE,
        nickname = "suspect",
        variant = GameVariant.CLASSIC,
        speed = Speed.RAPID,
    ).also {
        it.risk = risk
        it.engine = "fairy-stockfish"
        it.engineVersion = engineVersion
        it.moveTimeMs = moveTimeMs
        it.modelVersion = modelVersion
        it.insufficient = insufficient
        it.staked = true
    }

    private fun stored(reports: List<FairPlayReport>) {
        given(repository.findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc("suspect"))
            .willReturn(reports)
    }

    private fun runOf(
        risks: List<Double>,
        engineVersion: String = "sf-16",
    ) = risks.mapIndexed { index, risk -> report("g$index", risk, engineVersion = engineVersion) }

    @Test
    fun `a sustained bad run qualifies`() {
        stored(runOf(listOf(0.8, 0.75, 0.7, 0.72, 0.68, 0.71)))

        val assessment = service.assess("suspect")!!

        assertThat(assessment.qualifies).isTrue()
        assertThat(assessment.gamesOverFloor).isGreaterThanOrEqualTo(properties.autodetect.sustainedGames)
    }

    @Test
    fun `the assessment names the round of every game it weighed, newest first`() {
        // A series holds several rounds on one game id; the case the detector
        // opens names the round it is about (EG-489).
        stored(
            runOf(listOf(0.8, 0.75, 0.7, 0.72, 0.68, 0.71)).mapIndexed { index, it ->
                report(it.gameId, it.risk, roundNumber = index + 2)
            },
        )

        val assessment = service.assess("suspect")!!

        assertThat(assessment.gameIds.first()).isEqualTo("g0")
        assertThat(assessment.roundNumbers).hasSameSizeAs(assessment.gameIds)
        assertThat(assessment.roundNumbers.first()).isEqualTo(2)
    }

    @Test
    fun `one extraordinary game is not a pattern`() {
        // The false positive the rule this replaces was wide open to: a single
        // brilliant night carrying an average over the line.
        stored(runOf(listOf(0.99, 0.2, 0.15, 0.25, 0.18, 0.22)))

        val assessment = service.assess("suspect")!!

        assertThat(assessment.qualifies).isFalse()
        assertThat(assessment.aggregateRisk).isLessThan(properties.autodetect.openCaseRisk)
    }

    @Test
    fun `the worst game is discarded before averaging`() {
        val withOutlier = runOf(listOf(0.99, 0.5, 0.5, 0.5, 0.5, 0.5))

        stored(withOutlier)

        assertThat(service.assess("suspect")!!.aggregateRisk).isEqualTo(0.5)
    }

    @Test
    fun `a high average without enough bad games does not qualify`() {
        // Two very bad games and four ordinary ones can average high; the
        // sustained-games floor is what stops that being an accusation.
        stored(runOf(listOf(0.95, 0.95, 0.5, 0.5, 0.5, 0.5)))

        val assessment = service.assess("suspect")!!

        assertThat(assessment.gamesOverFloor).isLessThan(properties.autodetect.sustainedGames)
        assertThat(assessment.qualifies).isFalse()
    }

    @Test
    fun `too few comparable games means no assessment at all`() {
        stored(runOf(listOf(0.9, 0.9, 0.9)))

        assertThat(service.assess("suspect")).isNull()
    }

    @Test
    fun `games scored by a different engine build are not averaged in`() {
        // An engine upgrade shifts every match rate at once; mixing the two sides
        // of one looks exactly like a player who suddenly improved.
        val newest = runOf(listOf(0.9, 0.9), engineVersion = "sf-17")
        val older = runOf(listOf(0.1, 0.1, 0.1, 0.1, 0.1, 0.1), engineVersion = "sf-16")

        stored(newest + older)

        assertThat(service.assess("suspect")).isNull()
    }

    @Test
    fun `games scored by an older model version are not averaged in`() {
        val current = runOf(listOf(0.9, 0.9))
        val stale = List(6) { report("old$it", 0.1, modelVersion = properties.modelVersion - 1) }

        stored(current + stale)

        assertThat(service.assess("suspect")).isNull()
    }

    @Test
    fun `a game that could not be scored is not evidence of anything`() {
        val scored = runOf(listOf(0.9, 0.9, 0.9))
        val unscored = List(6) { report("u$it", null, insufficient = true) }

        stored(scored + unscored)

        assertThat(service.assess("suspect")).isNull()
    }

    @Test
    fun `the window never grows past its configured size`() {
        stored(runOf(List(20) { 0.9 }))

        assertThat(service.assess("suspect")!!.gamesConsidered)
            .isEqualTo(properties.autodetect.windowGames)
    }

    @Test
    fun `the published wording carries no numbers`() {
        stored(runOf(listOf(0.8, 0.75, 0.7, 0.72, 0.68, 0.71)))

        assertThat(service.assess("suspect")!!.publicEvidence).doesNotContainPattern("[0-9]")
    }

    @Test
    fun `a disabled detector assesses nobody`() {
        val disabled = FairPlayRiskService(repository, FairPlayProperties(enabled = false), AntiCheatProperties())

        assertThat(disabled.assess("suspect")).isNull()
        assertThat(disabled.candidates(java.util.Date())).isEmpty()
    }

    @Test
    fun `the master switch silences the detector on its own`() {
        // Both callers of this service are consequential — the tribunal scan
        // opens cases from it, the payout hold withholds money from it — so it
        // has to go quiet without anybody having to remember to also set
        // `fairplay.enabled`.
        val off = FairPlayRiskService(repository, FairPlayProperties(), AntiCheatProperties(enabled = false))

        assertThat(off.assess("suspect")).isNull()
        assertThat(off.candidates(java.util.Date())).isEmpty()

        verifyNoInteractions(repository)
    }

    @Test
    fun `a panel still sees the whole picture with the detector switched off`() {
        // `review` is the read path and is deliberately ungated. Routing it
        // through the action gate meant a moderator voting on an open case saw
        // "risk: —, games considered: 0" printed beside six scored games, with
        // no way to tell which of those was the truth. Hollowing out live
        // evidence is worse than either extreme.
        val off = FairPlayRiskService(repository, FairPlayProperties(), AntiCheatProperties(enabled = false))

        stored(runOf(listOf(0.8, 0.75, 0.7, 0.72, 0.68, 0.71)))

        val review = off.review("suspect")!!

        assertThat(review.aggregateRisk).isGreaterThan(0.0)
        assertThat(review.gamesConsidered).isEqualTo(6)

        // Reading is not accusing: the action path is still silent on the same
        // player, on the same data, at the same moment.
        assertThat(off.assess("suspect")).isNull()
    }
}
