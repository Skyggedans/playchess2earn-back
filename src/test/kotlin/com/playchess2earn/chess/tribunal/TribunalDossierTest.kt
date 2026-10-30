package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.fairplay.FairPlayQueryService
import com.playchess2earn.chess.fairplay.dto.FairPlayDossierDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.money.EarningsQueryService
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.http.HttpStatus
import java.util.Optional

/**
 * Who may read the detector's working.
 *
 * The public case text deliberately carries no numbers, so all of them live
 * here — which makes this endpoint the tuning oracle the design spent effort
 * avoiding, and its authorisation part of the design rather than boilerplate.
 */
class TribunalDossierTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val voteRepository = mock(TribunalVoteRepository::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val fairPlayQueryService = mock(FairPlayQueryService::class.java)

    private val props = TribunalProperties()
    private val appealPolicy = TribunalAppealPolicy(caseRepository, props)

    private val service =
        TribunalQueryService(
            caseRepository,
            voteRepository,
            moderatorService,
            userRepository,
            fairPlayQueryService,
            appealPolicy,
            mock(ModeratorBondService::class.java),
            mock(CalibrationService::class.java),
            props,
            mock(FairPlayRefundRepository::class.java),
            mock(GameRepository::class.java),
            mock(EarningsQueryService::class.java),
        )

    private val dossier =
        FairPlayDossierDto(
            nickname = "suspect",
            modelVersion = 1,
            aggregateRisk = 0.7,
            gamesConsidered = 6,
            gamesOverFloor = 4,
            games = emptyList(),
        )

    private fun case(status: CaseStatus): TribunalCase {
        val case = mock(TribunalCase::class.java)

        given(case.status).willReturn(status)
        given(case.accusedNickname).willReturn("suspect")
        given(caseRepository.findById(1L)).willReturn(Optional.of(case))

        return case
    }

    private fun onPanel(nickname: String) {
        given(voteRepository.findByCaseIdAndReviewerNickname(1L, nickname))
            .willReturn(mock(TribunalVote::class.java))
    }

    private fun reportsExist() {
        given(fairPlayQueryService.dossier("suspect")).willReturn(dossier)
    }

    @Test
    fun `an assigned reviewer can read the working on an open case`() {
        case(CaseStatus.OPEN)
        onPanel("panelist")
        reportsExist()

        assertThat(service.dossier(1L, "panelist")).isEqualTo(dossier)
    }

    @Test
    fun `a moderator not on the panel cannot fish through an open case`() {
        // Stronger than the role check in the URL rules: being a moderator does
        // not entitle you to another player's measurements.
        case(CaseStatus.OPEN)
        reportsExist()

        assertThatThrownBy { service.dossier(1L, "outsider") }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.FORBIDDEN)
    }

    @Test
    fun `once a case is resolved any moderator may read the working behind it`() {
        // The verdict and its panel are already public at that point; the
        // reasoning being reviewable is what makes the archive worth anything.
        case(CaseStatus.RESOLVED)
        reportsExist()

        assertThat(service.dossier(1L, "outsider")).isEqualTo(dossier)
    }

    @Test
    fun `an escalated case is open to review too`() {
        case(CaseStatus.ESCALATED)
        reportsExist()

        assertThat(service.dossier(1L, "outsider")).isEqualTo(dossier)
    }

    @Test
    fun `an account with no reports is a not-found, never an empty dossier`() {
        // "We measured nothing" and "we measured and found nothing" are different
        // answers, and a panel must not be shown one as the other.
        case(CaseStatus.RESOLVED)
        given(fairPlayQueryService.dossier("suspect")).willReturn(null)

        assertThatThrownBy { service.dossier(1L, "moderator") }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
    }

    @Test
    fun `an unknown case is a not-found`() {
        given(caseRepository.findById(99L)).willReturn(Optional.empty())

        assertThatThrownBy { service.dossier(99L, "moderator") }
            .isInstanceOf(ApiException::class.java)
            .hasFieldOrPropertyWithValue("status", HttpStatus.NOT_FOUND)
    }
}
