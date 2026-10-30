package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.tribunal.dto.AppealBlockReason
import com.playchess2earn.chess.tribunal.dto.AppealRequest
import com.playchess2earn.chess.tribunal.dto.AppealStateDto
import com.playchess2earn.chess.tribunal.dto.CastVoteRequest
import com.playchess2earn.chess.tribunal.dto.EligibilityDto
import com.playchess2earn.chess.tribunal.dto.ModeratorBondDto
import com.playchess2earn.chess.tribunal.dto.TribunalModeratorStatusDto
import com.playchess2earn.chess.tribunal.dto.TribunalResolvedCaseDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication
import java.math.BigDecimal


class TribunalControllerTest {

    private val tribunalService = mock(TribunalService::class.java)
    private val queryService = mock(TribunalQueryService::class.java)
    private val moderatorService = mock(TribunalModeratorService::class.java)
    private val calibrationService = mock(CalibrationService::class.java)
    private val moderatorBondService = mock(ModeratorBondService::class.java)
    private val userService = mock(UserService::class.java)

    private val controller =
        TribunalController(
            tribunalService,
            queryService,
            moderatorService,
            calibrationService,
            moderatorBondService,
            userService,
        )

    private fun user(id: Long, nickname: String) =
        User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    @Test
    fun openCasesDelegatesWithoutAViewerWhenAnonymous() {
        given(queryService.openCases(null)).willReturn(emptyList())

        assertThat(controller.openCases(null)).isEmpty()
        verify(queryService).openCases(null)
    }

    @Test
    fun archivedCaseDelegatesToTheQueryService() {
        val resolved = TribunalResolvedCaseDto(
            id = 1531L,
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            title = "Engine assistance",
            accused = "winged004",
            resolvedAt = 1_700_000_000_000,
            verdict = Verdict.GUILTY,
            penaltySummary = "−40 reputation · winnings from the flagged games returned",
            evidence = "Average engine match 96% across 4 recent rated games",
            agree = 4,
            total = 5,
            panel = emptyList(),
        )

        given(queryService.archivedCase(1531L)).willReturn(resolved)

        assertThat(controller.archivedCase(1531L).id).isEqualTo(1531L)
        verify(queryService).archivedCase(1531L)
    }

    @Test
    fun voteDelegatesWithTheCallerNickname() {
        val auth = mock(Authentication::class.java)
        given(userService.getAuthenticatedUser(auth)).willReturn(user(1L, "mod"))

        controller.vote(auth, 5L, CastVoteRequest(VoteChoice.GUILTY, "a valid written rationale here"))

        verify(tribunalService).castVote("mod", 5L, VoteChoice.GUILTY, "a valid written rationale here")
    }

    @Test
    fun becomeModeratorGrantsThenReturnsStatus() {
        val auth = mock(Authentication::class.java)
        given(userService.getAuthenticatedUser(auth)).willReturn(user(9L, "cand"))
        given(queryService.moderatorStatus(9L)).willReturn(
            TribunalModeratorStatusDto(
                isModerator = true,
                accuracyPct = 90,
                reviewedCount = 3,
                eligibility =
                    EligibilityDto(
                        reputationHave = 95,
                        reputationNeed = 90,
                        gamesHave = 600,
                        gamesNeed = 500,
                        accountAgeMonthsHave = 12,
                        accountAgeMonthsNeed = 6,
                        calibrationPassed = true,
                        calibrationScore = 7,
                        calibrationPassMark = 6,
                        calibrationQuestions = 8,
                        bondHeldUsd = BigDecimal("20.00"),
                        bondRequiredUsd = BigDecimal("20.00"),
                        meetsBaseline = true,
                        meetsAll = true,
                    ),
                bond =
                    ModeratorBondDto(
                        requiredUsd = BigDecimal("20.00"),
                        heldUsd = BigDecimal("20.00"),
                        state = ModeratorBondState.HELD,
                        postedAt = 1_700_000_000_000,
                        settledAt = null,
                        returnAccuracyPct = 70,
                    ),
                calibration = null,
                earningsThisMonthUsd = BigDecimal.ZERO,
            ),
        )

        val dto = controller.becomeModerator(auth)

        verify(moderatorService).becomeModerator(9L)
        assertThat(dto.isModerator).isTrue()
    }

    @Test
    fun appealDelegatesToTheServiceWithTheAuthenticatedNickname() {
        val authentication = mock(Authentication::class.java)
        val state =
            AppealStateDto(
                originalCaseId = 1531L,
                canAppeal = false,
                blockedBy = AppealBlockReason.ALREADY_APPEALED,
                appealDeadline = null,
                minStatementChars = 40,
                appealCaseId = 1600L,
                appealStatus = CaseStatus.OPEN,
                appealFiledAt = 1_700_000_000_000,
                appealVotesIn = 0,
                appealVotesNeeded = 5,
                appealClosesAt = 1_700_259_200_000,
                appealOutcome = null,
                overturnedAt = null,
            )

        given(userService.getAuthenticatedUser(authentication)).willReturn(user(7L, "winged004"))
        given(queryService.appealState(1531L, "winged004")).willReturn(state)

        // The appellant is never taken from the request body — only from the
        // session, or anyone could appeal on anyone's behalf.
        assertThat(controller.appeal(authentication, 1531L, AppealRequest("my statement, at length"))).isEqualTo(state)
        verify(tribunalService).openAppeal(1531L, "winged004", "my statement, at length")
    }

    @Test
    fun appealStateDelegatesToTheQueryServiceWithTheAuthenticatedNickname() {
        val authentication = mock(Authentication::class.java)

        given(userService.getAuthenticatedUser(authentication)).willReturn(user(7L, "winged004"))
        given(queryService.appealState(1531L, "winged004")).willReturn(
            AppealStateDto(
                originalCaseId = 1531L,
                canAppeal = true,
                blockedBy = null,
                appealDeadline = 1_701_000_000_000,
                minStatementChars = 40,
                appealCaseId = null,
                appealStatus = null,
                appealFiledAt = null,
                appealVotesIn = null,
                appealVotesNeeded = null,
                appealClosesAt = null,
                appealOutcome = null,
                overturnedAt = null,
            ),
        )

        assertThat(controller.appealState(authentication, 1531L).canAppeal).isTrue()
        verify(queryService).appealState(1531L, "winged004")
    }
}
