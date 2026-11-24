package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.collusion.CollusionHoldService
import com.playchess2earn.chess.fairplay.FairPlayAssessment
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.crypto.PayoutHold
import com.playchess2earn.chess.shared.reputation.ReputationStandingPort
import com.playchess2earn.chess.shared.reputation.ReputationGuard
import com.playchess2earn.chess.shared.reputation.ReputationGatingProperties
import com.playchess2earn.chess.shared.reputation.ReputationBand
import com.playchess2earn.chess.shared.reputation.ReputationStanding
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import java.util.Optional
import java.time.Duration

/**
 * Whether a withdrawal approves itself or waits for a human.
 *
 * This is the most user-visible thing the anti-cheat system does — a player
 * notices money not moving long before they notice a report they cannot see —
 * so which switch governs which reason is a decision worth pinning.
 */
class PayoutHoldAdapterTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val riskService = mock(FairPlayRiskService::class.java)
    private val collusionHoldService = mock(CollusionHoldService::class.java)
    private val userRepository = mock(UserRepository::class.java)

    private val suspect = User(id = 1L, email = "s@example.com", nickname = "suspect", roles = listOf(UserRole.USER))

    private val standingPort = mock(ReputationStandingPort::class.java)

    private fun reputationGuard(enforce: Boolean = true) =
        ReputationGuard(standingPort, ReputationGatingProperties(enforce = enforce))

    private fun adapter(
        autodetect: Boolean = true,
        antiCheat: Boolean = true,
        gatingEnforced: Boolean = true,
    ) = PayoutHoldAdapter(
        tribunalCaseRepository = caseRepository,
        riskService = riskService,
        collusionHoldService = collusionHoldService,
        userRepository = userRepository,
        properties = TribunalAutoDetectProperties(enabled = autodetect),
        antiCheat = AntiCheatProperties(enabled = antiCheat),
        reputationGuard = reputationGuard(enforce = gatingEnforced),
    )

    private fun knownUser() {
        given(userRepository.findById(1L)).willReturn(Optional.of(suspect))
    }

    private fun openCase(open: Boolean) {
        given(
            caseRepository.existsByAccusedNicknameAndTypeAndStatusAndAppealOfCaseIdIsNull(
                "suspect",
                TribunalCaseType.ENGINE_ASSISTANCE,
                CaseStatus.OPEN,
            ),
        ).willReturn(open)
    }

    private fun risk(aggregate: Double) {
        given(riskService.assess("suspect")).willReturn(
            FairPlayAssessment(
                nickname = "suspect",
                qualifies = false,
                aggregateRisk = aggregate,
                gamesConsidered = 6,
                gamesOverFloor = 4,
                gameIds = listOf("g1"),
                publicEvidence = "Automated fair-play review flagged this account's recent staked games.",
            ),
        )
    }

    @Test
    fun `an open engine-assistance case holds the payout`() {
        knownUser()
        openCase(true)

        assertThat(adapter().hold(1L)).isNotNull()
    }

    @Test
    fun `a reading heading towards a case holds the payout before the scan gets there`() {
        // The detector wakes on a schedule; without this, the hours between a
        // suspicious game and a case being opened are enough to cash out.
        knownUser()
        openCase(false)
        risk(TribunalAutoDetectProperties().holdRisk + 0.05)

        assertThat(adapter().hold(1L)).isNotNull()
    }

    @Test
    fun `shadow mode holds nobody pre-emptively`() {
        // THE regression test. Shadow mode is ANALYSIS_ENABLED=true with
        // TRIBUNAL_AUTODETECT_ENABLED=false, and it promises that reports
        // accumulate while nobody is acted upon. This hold used to read the risk
        // service directly, so the moment the engine came on for calibration,
        // honest players would have found their withdrawals stopping — an
        // automated action on thresholds that were by definition not yet fitted.
        knownUser()
        openCase(false)
        risk(0.99)

        given(collusionHoldService.isUnderReview(1L)).willReturn(false)

        assertThat(adapter(autodetect = false).hold(1L)).isNull()

        verifyNoInteractions(riskService)
    }

    @Test
    fun `an open case still holds in shadow mode`() {
        // A case exists because a human, or a deliberately-enabled detector, put
        // it there. Switching the detector off does not un-accuse anybody.
        knownUser()
        openCase(true)

        assertThat(adapter(autodetect = false).hold(1L)).isNotNull()
    }

    @Test
    fun `a collusion finding holds the payout`() {
        knownUser()
        openCase(false)
        risk(0.0)

        given(collusionHoldService.isUnderReview(1L)).willReturn(true)

        assertThat(adapter().hold(1L)).isNotNull()
    }

    @Test
    fun `the master switch releases every hold and costs nothing`() {
        // A kill switch that leaves the effect players actually notice still
        // running is not a kill switch. Nothing is even looked up.
        assertThat(adapter(antiCheat = false).hold(1L)).isNull()

        verifyNoInteractions(userRepository)
        verifyNoInteractions(caseRepository)
        verifyNoInteractions(riskService)
        verifyNoInteractions(collusionHoldService)
    }

    @Test
    fun `a clean account is not held`() {
        knownUser()
        openCase(false)
        risk(0.1)

        given(collusionHoldService.isUnderReview(1L)).willReturn(false)

        assertThat(adapter().hold(1L)).isNull()
    }

    @Test
    fun `no reason ever carries a number or an address`() {
        // Every string here is stored on the withdrawal and shown to the user,
        // so a threshold or a matched address would be a tuning oracle.
        knownUser()

        val reasons = mutableListOf<String>()

        openCase(true)
        adapter().hold(1L)?.reason?.let(reasons::add)

        openCase(false)
        risk(0.99)
        adapter().hold(1L)?.reason?.let(reasons::add)

        risk(0.0)
        given(collusionHoldService.isUnderReview(1L)).willReturn(true)
        adapter().hold(1L)?.reason?.let(reasons::add)

        assertThat(reasons).hasSize(3)
        reasons.forEach {
            assertThat(it).doesNotContainPattern("[0-9]")
            assertThat(it.lowercase()).doesNotContain("address", "cluster", "0x")
        }
    }

    // ------------------------------------------------------ reputation band

    private fun band(b: ReputationBand) {
        given(standingPort.standingFor(1L)).willReturn(ReputationStanding(score = b.min, band = b))
    }

    @Test
    fun `a warning band carries a delayed hold`() {
        knownUser()
        openCase(false)
        risk(0.0)
        band(ReputationBand.WARNING)

        val hold = adapter().hold(1L)

        assertThat(hold).isNotNull()
        // A term, not a queue. This is what makes "held 48 h" literally true.
        assertThat(hold?.delay).isEqualTo(Duration.ofHours(48))
    }

    @Test
    fun `a restricted band carries an indefinite hold`() {
        knownUser()
        openCase(false)
        risk(0.0)
        band(ReputationBand.RESTRICTED)

        val hold = adapter().hold(1L)

        assertThat(hold).isNotNull()
        assertThat(hold?.delay).isNull()
    }

    /**
     * A live review is never turned into a countdown: the fair-play reasons come
     * first and carry no delay, so the money cannot release itself mid-review.
     */
    @Test
    fun `an open engine case outranks the band hold`() {
        knownUser()
        openCase(true)
        band(ReputationBand.WARNING)

        assertThat(adapter().hold(1L)?.delay).isNull()
    }

    /**
     * The band is a consequence of decisions humans and panels already made, so
     * it is gated on `reputation.gating.enforce` rather than on the detector's
     * master switch.
     */
    @Test
    fun `the band hold survives anti-cheat being off but not gating being off`() {
        knownUser()
        band(ReputationBand.RESTRICTED)

        assertThat(adapter(antiCheat = false).hold(1L)).isNotNull()
        assertThat(adapter(gatingEnforced = false).hold(1L)).isNull()
    }

    @Test
    fun `a good band is not held at all`() {
        knownUser()
        openCase(false)
        risk(0.0)
        band(ReputationBand.GOOD)

        assertThat(adapter().hold(1L)).isNull()
    }

    @Test
    fun `an open puzzle fair-play report holds the payout (EG-818)`() {
        knownUser()
        openCase(false)
        risk(0.0)

        given(riskService.isHeldForPuzzles(1L)).willReturn(true)

        assertThat(adapter().hold(1L)).isNotNull()
    }

    @Test
    fun `a puzzle report holds nobody in shadow mode`() {
        knownUser()
        openCase(false)

        given(riskService.isHeldForPuzzles(1L)).willReturn(true)

        assertThat(adapter(autodetect = false).hold(1L)).isNull()
    }
}
