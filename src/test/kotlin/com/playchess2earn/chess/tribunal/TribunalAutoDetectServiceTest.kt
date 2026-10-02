package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayAssessment
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

class TribunalAutoDetectServiceTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val tribunalService = mock(TribunalService::class.java)
    private val riskService = mock(FairPlayRiskService::class.java)

    // Ships off — the thresholds are priors until they are calibrated against
    // live data — so every case below has to switch it on explicitly.
    private val props = TribunalAutoDetectProperties(enabled = true)

    private val service =
        TribunalAutoDetectService(caseRepository, tribunalService, riskService, props, AntiCheatProperties())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun candidates(vararg nicknames: String) {
        given(riskService.candidates(nn(any(Date::class.java)))).willReturn(nicknames.toList())
    }

    private fun assessment(
        nickname: String = "suspect",
        qualifies: Boolean = true,
        aggregateRisk: Double = 0.7,
    ) = FairPlayAssessment(
        nickname = nickname,
        qualifies = qualifies,
        aggregateRisk = aggregateRisk,
        gamesConsidered = 6,
        gamesOverFloor = 4,
        gameIds = listOf("g1", "g2"),
        roundNumbers = listOf(3, 1),
        publicEvidence = "Automated fair-play review flagged this account's recent staked games.",
    )

    private fun assessed(
        nickname: String,
        assessment: FairPlayAssessment?,
    ) {
        given(riskService.assess(nickname)).willReturn(assessment)
    }

    private fun hasOpenCase(
        nickname: String,
        open: Boolean,
    ) {
        given(
            caseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
                nickname,
                TribunalCaseType.ENGINE_ASSISTANCE,
                CaseStatus.OPEN,
            ),
        ).willReturn(open)
    }

    private fun acquittedAt(
        nickname: String,
        resolvedAt: Instant?,
    ) {
        val case = mock(TribunalCase::class.java)

        given(case.resolvedAt).willReturn(resolvedAt?.let { Date.from(it) })
        given(
            caseRepository.findFirstByAccusedNicknameAndTypeAndVerdictAndTimedOutFalseOrderByResolvedAtDesc(
                nickname,
                TribunalCaseType.ENGINE_ASSISTANCE,
                Verdict.NOT_GUILTY,
            ),
        ).willReturn(case)
    }

    @Test
    fun `a qualifying assessment opens exactly one case`() {
        candidates("suspect")
        assessed("suspect", assessment())
        hasOpenCase("suspect", false)

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(
            nn(eq("g1")),
            any(),
            nn(eq("suspect")),
            anyString(),
            isNull(),
        )
    }

    @Test
    fun `a case the detector opens names the round of the newest flagged report`() {
        // EG-489: the case is about a round, not about a game — a series holds
        // several, and a verdict refunds the one the case names.
        candidates("suspect")
        assessed("suspect", assessment())
        hasOpenCase("suspect", false)

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(
            nn(eq("g1")),
            eq(3),
            nn(eq("suspect")),
            anyString(),
            isNull(),
        )
    }

    @Test
    fun `an assessment that does not qualify opens nothing`() {
        candidates("clean")
        assessed("clean", assessment(nickname = "clean", qualifies = false))

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun `a player the detector cannot assess is left alone`() {
        // Too few comparable games, or none scored — silence, not an accusation.
        candidates("thin")
        assessed("thin", null)

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun `no duplicate while a case is already open`() {
        candidates("suspect")
        assessed("suspect", assessment())
        hasOpenCase("suspect", true)

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun `an acquittal is respected for the cooldown`() {
        // The bug this fixes: the same games stay the player's most recent ones,
        // so before the cooldown every scan re-accused on evidence a panel had
        // already rejected — forever.
        candidates("cleared")
        assessed("cleared", assessment(nickname = "cleared", aggregateRisk = 0.7))
        hasOpenCase("cleared", false)
        acquittedAt("cleared", Instant.now().minus(Duration.ofDays(1)))

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun `once the cooldown has passed the question can be reopened`() {
        candidates("cleared")
        assessed("cleared", assessment(nickname = "cleared"))
        hasOpenCase("cleared", false)
        acquittedAt("cleared", Instant.now().minus(props.reopenCooldown).minus(Duration.ofDays(1)))

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(nn(any()), any(), nn(eq("cleared")), anyString(), isNull())
    }

    @Test
    fun `a markedly worse picture reopens it early`() {
        candidates("cleared")
        assessed("cleared", assessment(nickname = "cleared", aggregateRisk = props.reopenRisk + 0.05))
        hasOpenCase("cleared", false)
        acquittedAt("cleared", Instant.now().minus(Duration.ofDays(1)))

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(nn(any()), any(), nn(eq("cleared")), anyString(), isNull())
    }

    @Test
    fun `an acquittal with no recorded date does not block anything`() {
        candidates("cleared")
        assessed("cleared", assessment(nickname = "cleared"))
        hasOpenCase("cleared", false)
        acquittedAt("cleared", null)

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(nn(any()), any(), nn(eq("cleared")), anyString(), isNull())
    }

    @Test
    fun `one scan cannot swamp the panel`() {
        // Moderator throughput is the real limit on enforcement; an unbounded
        // scan would open more cases than anyone can hear.
        val many = (1..(props.maxCasesPerScan + 5)).map { "suspect$it" }

        candidates(*many.toTypedArray())
        many.forEach {
            assessed(it, assessment(nickname = it))
            hasOpenCase(it, false)
        }

        service.scan()

        verify(tribunalService, times(props.maxCasesPerScan))
            .openEngineAssistanceCase(nn(any()), any(), anyString(), anyString(), isNull())
    }

    @Test
    fun `the detector never sets a stake or touches an account`() {
        candidates("suspect")
        assessed("suspect", assessment())
        hasOpenCase("suspect", false)

        service.scan()

        val stake = ArgumentCaptor.forClass(BigDecimal::class.java)

        verify(tribunalService).openEngineAssistanceCase(
            nn(any()),
            any(),
            anyString(),
            anyString(),
            stake.capture(),
        )

        assertThat(stake.value).isNull()
    }

    @Test
    fun `the published evidence carries no numbers`() {
        // It is rendered verbatim on public endpoints. A rate or a threshold
        // there is a tuning oracle: it tells a cheater what to stay under.
        candidates("suspect")
        assessed("suspect", assessment())
        hasOpenCase("suspect", false)

        service.scan()

        val evidence = ArgumentCaptor.forClass(String::class.java)

        verify(tribunalService).openEngineAssistanceCase(
            nn(any()),
            any(),
            anyString(),
            nn(evidence.capture()),
            isNull(),
        )

        assertThat(evidence.value).doesNotContainPattern("[0-9]")
    }

    @Test
    fun `a disabled detector does not even look`() {
        // The shipped default: reports are still written, but nobody is accused
        // until the thresholds have been calibrated against real players.
        val disabled =
            TribunalAutoDetectService(
                caseRepository,
                tribunalService,
                riskService,
                TribunalAutoDetectProperties(),
                AntiCheatProperties(),
            )

        assertThat(TribunalAutoDetectProperties().enabled).isFalse()

        disabled.scan()

        verifyNoInteractions(riskService)
        verify(tribunalService, never()).openEngineAssistanceCase(nn(any()), any(), anyString(), anyString(), isNull())
    }

    /**
     * A cheat must not buy 30 days' immunity by the panel simply not showing up.
     *
     * The filter lives in the derived query name, so this pins that the detector
     * asks for a real acquittal — revert the name and this stops being called.
     */
    @Test
    fun `a timed-out acquittal does not buy a reopen cooldown`() {
        candidates("cleared")
        assessed("cleared", assessment(nickname = "cleared", aggregateRisk = 0.7))
        hasOpenCase("cleared", false)
        // What the repository returns once timed-out rows are excluded.
        given(
            caseRepository.findFirstByAccusedNicknameAndTypeAndVerdictAndTimedOutFalseOrderByResolvedAtDesc(
                "cleared",
                TribunalCaseType.ENGINE_ASSISTANCE,
                Verdict.NOT_GUILTY,
            ),
        ).willReturn(null)

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(nn(any()), any(), nn(eq("cleared")), anyString(), isNull())
        verify(caseRepository).findFirstByAccusedNicknameAndTypeAndVerdictAndTimedOutFalseOrderByResolvedAtDesc(
            "cleared",
            TribunalCaseType.ENGINE_ASSISTANCE,
            Verdict.NOT_GUILTY,
        )
    }
}
