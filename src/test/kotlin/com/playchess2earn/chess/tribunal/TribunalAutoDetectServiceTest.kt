package com.playchess2earn.chess.tribunal

import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.util.Date


class TribunalAutoDetectServiceTest {

    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val tribunalService = mock(TribunalService::class.java)
    private val props = TribunalAutoDetectProperties() // threshold 92, window 4
    private val service = TribunalAutoDetectService(caseRepository, tribunalService, props)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun candidates(vararg nicks: String) {
        given(caseRepository.findRecentlyAnalyzedRatedNicknames(nn(any(Date::class.java))))
            .willReturn(nicks.toList())
    }

    @Test
    fun opensOneEngineCaseWhenAverageAccuracyClearsTheThreshold() {
        candidates("cheater")
        given(caseRepository.findRecentRatedAccuracies("cheater", 4))
            .willReturn(listOf(95.0, 96.0, 94.0, 93.0)) // avg 94.5 >= 92
        given(
            caseRepository.existsByAccusedNicknameAndTypeAndStatus(
                "cheater", TribunalCaseType.ENGINE_ASSISTANCE, CaseStatus.OPEN,
            ),
        ).willReturn(false)

        service.scan()

        verify(tribunalService).openEngineAssistanceCase(isNull(), nn(eq("cheater")), anyString(), isNull())
    }

    @Test
    fun opensNothingBelowTheThreshold() {
        candidates("clean")
        given(caseRepository.findRecentRatedAccuracies("clean", 4))
            .willReturn(listOf(80.0, 85.0, 78.0, 88.0)) // avg well below 92

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun opensNothingWithFewerThanTheWindowOfGames() {
        candidates("thin")
        given(caseRepository.findRecentRatedAccuracies("thin", 4))
            .willReturn(listOf(99.0, 99.0)) // only 2 games

        service.scan()

        verifyNoInteractions(tribunalService)
    }

    @Test
    fun doesNotOpenADuplicateWhileAnEngineCaseIsAlreadyOpen() {
        candidates("cheater")
        given(caseRepository.findRecentRatedAccuracies("cheater", 4))
            .willReturn(listOf(95.0, 96.0, 94.0, 93.0))
        given(
            caseRepository.existsByAccusedNicknameAndTypeAndStatus(
                "cheater", TribunalCaseType.ENGINE_ASSISTANCE, CaseStatus.OPEN,
            ),
        ).willReturn(true)

        service.scan()

        verifyNoInteractions(tribunalService)
    }
}
