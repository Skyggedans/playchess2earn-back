package com.playchess2earn.chess.tribunal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


class TribunalCaseTypeTest {
    @Test
    fun mapsPenaltiesAndReasonsAlignedToTheReputationRules() {
        assertThat(TribunalCaseType.CHAT_ABUSE.penaltyDelta).isEqualTo(-5)
        assertThat(TribunalCaseType.SANDBAGGING.penaltyDelta).isEqualTo(-15)
        assertThat(TribunalCaseType.WIN_TRADING.penaltyDelta).isEqualTo(-25)
        assertThat(TribunalCaseType.MULTI_ACCOUNTING.penaltyDelta).isEqualTo(-30)
        assertThat(TribunalCaseType.ENGINE_ASSISTANCE.penaltyDelta).isEqualTo(-40)
    }

    @Test
    fun everyPenaltyIsNegativeAndCarriesReasonAndSummary() {
        assertThat(TribunalCaseType.entries.map { it.penaltyDelta }).allMatch { it < 0 }
        assertThat(TribunalCaseType.entries).allMatch {
            it.title.isNotBlank() && it.verdictReason.isNotBlank() && it.penaltySummary.isNotBlank()
        }
    }
}
