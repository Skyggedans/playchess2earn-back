package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.collusion.CollusionHoldService
import com.playchess2earn.chess.fairplay.FairPlayAssessment
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import java.util.Optional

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

    private fun adapter(
        autodetect: Boolean = true,
        antiCheat: Boolean = true,
    ) = PayoutHoldAdapter(
        tribunalCaseRepository = caseRepository,
        riskService = riskService,
        collusionHoldService = collusionHoldService,
        userRepository = userRepository,
        properties = TribunalAutoDetectProperties(enabled = autodetect),
        antiCheat = AntiCheatProperties(enabled = antiCheat),
    )

    private fun knownUser() {
        given(userRepository.findById(1L)).willReturn(Optional.of(suspect))
    }

    private fun openCase(open: Boolean) {
        given(
            caseRepository.existsByAccusedNicknameAndTypeAndStatus(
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

        assertThat(adapter().holdReason(1L)).isNotNull()
    }

    @Test
    fun `a reading heading towards a case holds the payout before the scan gets there`() {
        // The detector wakes on a schedule; without this, the hours between a
        // suspicious game and a case being opened are enough to cash out.
        knownUser()
        openCase(false)
        risk(TribunalAutoDetectProperties().holdRisk + 0.05)

        assertThat(adapter().holdReason(1L)).isNotNull()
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

        assertThat(adapter(autodetect = false).holdReason(1L)).isNull()

        verifyNoInteractions(riskService)
    }

    @Test
    fun `an open case still holds in shadow mode`() {
        // A case exists because a human, or a deliberately-enabled detector, put
        // it there. Switching the detector off does not un-accuse anybody.
        knownUser()
        openCase(true)

        assertThat(adapter(autodetect = false).holdReason(1L)).isNotNull()
    }

    @Test
    fun `a collusion finding holds the payout`() {
        knownUser()
        openCase(false)
        risk(0.0)

        given(collusionHoldService.isUnderReview(1L)).willReturn(true)

        assertThat(adapter().holdReason(1L)).isNotNull()
    }

    @Test
    fun `the master switch releases every hold and costs nothing`() {
        // A kill switch that leaves the effect players actually notice still
        // running is not a kill switch. Nothing is even looked up.
        assertThat(adapter(antiCheat = false).holdReason(1L)).isNull()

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

        assertThat(adapter().holdReason(1L)).isNull()
    }

    @Test
    fun `no reason ever carries a number or an address`() {
        // Every string here is stored on the withdrawal and shown to the user,
        // so a threshold or a matched address would be a tuning oracle.
        knownUser()

        val reasons = mutableListOf<String>()

        openCase(true)
        adapter().holdReason(1L)?.let(reasons::add)

        openCase(false)
        risk(0.99)
        adapter().holdReason(1L)?.let(reasons::add)

        risk(0.0)
        given(collusionHoldService.isUnderReview(1L)).willReturn(true)
        adapter().holdReason(1L)?.let(reasons::add)

        assertThat(reasons).hasSize(3)
        reasons.forEach {
            assertThat(it).doesNotContainPattern("[0-9]")
            assertThat(it.lowercase()).doesNotContain("address", "cluster", "0x")
        }
    }
}
