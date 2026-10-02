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
     * not a lock. Both mechanisms exist now — see `chatMuteDays` and
     * `refundsVictim`.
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

    /**
     * Who gets paid back when a verdict lands, and who does not.
     *
     * Only engine assistance. Sandbagging is deliberate LOSING — there is no
     * beaten opponent to repay — and the collusion types are agreements between
     * accounts rather than a victim on the far side of one board.
     */
    @Test
    fun onlyEngineAssistanceRefundsTheVictim() {
        assertThat(TribunalCaseType.ENGINE_ASSISTANCE.refundsVictim).isTrue()
        assertThat(
            TribunalCaseType.entries.filter { it.refundsVictim },
        ).containsExactly(TribunalCaseType.ENGINE_ASSISTANCE)
    }

    /**
     * Whose won round stops counting (EG-445): the fair-play case — engine
     * assistance — and no other. A chat verdict says nothing about the board,
     * a sandbagger lost on purpose, and the collusion types are decided about
     * accounts, not about one round's result.
     */
    @Test
    fun onlyEngineAssistanceTakesAWonRoundOutOfTheScore() {
        assertThat(TribunalCaseType.entries.filter { it.annulsWonRound })
            .containsExactly(TribunalCaseType.ENGINE_ASSISTANCE)
    }

    /**
     * The published sentence must be one the code carries out.
     *
     * SANDBAGGING used to read "· winnings from the flagged pool returned". There
     * is no pool in the schema and nobody to repay, so the promise was retired
     * rather than left standing unkept. ENGINE_ASSISTANCE keeps its clawback
     * clause because [onlyEngineAssistanceRefundsTheVictim] now makes it true.
     */
    @Test
    fun onlyASentenceThatIsCarriedOutMayPromiseAClawback() {
        assertThat(TribunalCaseType.SANDBAGGING.penaltySummary).isEqualTo("−15 reputation")

        val promising = TribunalCaseType.entries.filter { "returned" in it.penaltySummary }

        assertThat(promising).containsExactly(TribunalCaseType.ENGINE_ASSISTANCE)
        assertThat(promising).allMatch { it.refundsVictim }
    }
}
