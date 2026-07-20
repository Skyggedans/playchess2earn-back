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

    /**
     * Deliberately brittle: this decides who gets locked out and for how long,
     * so a sentencing change should require editing a test that says so.
     *
     * The three NONE types promise a mute or a clawback in their penaltySummary,
     * not a lock — and neither mechanism exists yet.
     */
    @Test
    fun mapsTheAccessSanctionEachVerdictCarries() {
        assertThat(TribunalCaseType.CHAT_ABUSE.lockPolicy).isEqualTo(TribunalLockPolicy.NONE)
        assertThat(TribunalCaseType.SANDBAGGING.lockPolicy).isEqualTo(TribunalLockPolicy.NONE)
        assertThat(TribunalCaseType.WIN_TRADING.lockPolicy).isEqualTo(TribunalLockPolicy.NONE)
        assertThat(TribunalCaseType.MULTI_ACCOUNTING.lockPolicy).isEqualTo(TribunalLockPolicy.TEMPORARY)
        assertThat(TribunalCaseType.ENGINE_ASSISTANCE.lockPolicy).isEqualTo(TribunalLockPolicy.PERMANENT)
    }

    /** Both lockout-screen branches — "Locked permanently" and "Locked until <date>" — stay reachable. */
    @Test
    fun bothLockTermsAreReachableByARealVerdict() {
        assertThat(TribunalCaseType.entries.map { it.lockPolicy })
            .contains(TribunalLockPolicy.PERMANENT, TribunalLockPolicy.TEMPORARY)
    }
}
