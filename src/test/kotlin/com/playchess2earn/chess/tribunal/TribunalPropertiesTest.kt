package com.playchess2earn.chess.tribunal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * The published policy, pinned.
 *
 * Same doctrine as [TribunalCaseTypeTest]: these numbers are promised to players
 * in writing on the lockout and appeal screens, so changing one has to mean
 * editing a test that says so out loud rather than a default nobody reads.
 */
class TribunalPropertiesTest {
    private val props = TribunalProperties()

    /** "Answer within 72 hours" — the appeal screen, verbatim. */
    @Test
    fun `the voting window is seventy-two hours`() {
        assertThat(props.votingWindow).isEqualTo(Duration.ofHours(72))
    }

    /** "It takes 4 of 5 votes to overturn the verdict." */
    @Test
    fun `it takes four of five to carry a case`() {
        assertThat(props.panelSize).isEqualTo(5)
        assertThat(props.verdictThreshold).isEqualTo(4)
    }

    /**
     * There is no staff queue behind ESCALATED, so a case sent there waits
     * forever. Until one exists it is drained on the next sweep.
     */
    @Test
    fun `escalations are drained on the next tick by default`() {
        assertThat(props.escalationGrace).isEqualTo(Duration.ZERO)
    }

    /** Long enough that a fortnight away is not a forfeit. */
    @Test
    fun `an appeal can be filed for a fortnight`() {
        assertThat(props.appealWindow).isEqualTo(Duration.ofDays(14))
    }

    /**
     * Null in code, set to the deploy instant in config when appeals ship —
     * otherwise not one already-decided case is appealable on day one, including
     * every permanent lock currently in force.
     */
    @Test
    fun `the appeal amnesty is off unless configured`() {
        assertThat(props.appealGraceUntil).isNull()
    }
}
