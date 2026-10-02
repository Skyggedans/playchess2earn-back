package com.playchess2earn.chess.tribunal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/** A win-trading case is about the round its finding names (EG-489). */
class CollusionCaseAdapterTest {
    private val tribunalService = mock(TribunalService::class.java)
    private val adapter = CollusionCaseAdapter(tribunalService, mock(TribunalCaseRepository::class.java))

    @Test
    fun `the case keeps the round of its finding`() {
        given(tribunalService.openCollusionCase(TribunalCaseType.WIN_TRADING, "g1", 2, "dumper", "evidence", 7L))
            .willReturn(
                TribunalCase(
                    id = 11L,
                    gameId = "g1",
                    roundNumber = 2,
                    type = TribunalCaseType.WIN_TRADING,
                    accusedNickname = "dumper",
                    status = CaseStatus.OPEN,
                ),
            )

        assertThat(adapter.openWinTradingCase("dumper", "g1", 2, "evidence", 7L)).isEqualTo(11L)
    }
}
