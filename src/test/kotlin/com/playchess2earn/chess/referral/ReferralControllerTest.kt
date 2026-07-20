package com.playchess2earn.chess.referral

import com.playchess2earn.chess.referral.dto.*
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import jakarta.servlet.http.HttpServletRequest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication
import java.math.BigDecimal


class ReferralControllerTest {

    private val referralService = mock(ReferralService::class.java)
    private val referralQueryService = mock(ReferralQueryService::class.java)
    private val userService = mock(UserService::class.java)
    private val controller = ReferralController(referralService, referralQueryService, userService)

    private val authentication = mock(Authentication::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val user = User(
        id = 1L,
        email = "winged004@example.com",
        nickname = "winged004",
        roles = listOf(UserRole.USER),
    )

    private val summary = ReferralSummaryDto(
        code = "WINGED004",
        link = "https://playchess2earn.com/join/WINGED004",
        referrerReward = BigDecimal("5.00"),
        friendBonus = BigDecimal("3.00"),
        invitedCount = 24,
        joinedCount = 11,
        activeCount = 7,
        available = BigDecimal("25.00"),
        clearing = BigDecimal("10.00"),
        earnedTotal = BigDecimal("35.00"),
        leaderboardPrivacy = LeaderboardPrivacy.HIDDEN,
    )

    private fun stubUser() {
        given(userService.getAuthenticatedUser(nn(any(Authentication::class.java)))).willReturn(user)
    }

    @Test
    fun summaryDelegatesToTheQueryService() {
        stubUser()
        given(referralQueryService.getSummary(user)).willReturn(summary)

        assertThat(controller.summary(authentication)).isEqualTo(summary)
    }

    @Test
    fun invitesDelegatesToTheQueryService() {
        stubUser()
        val invites = listOf(ReferralInviteDto("pawn_stars99", 1L, ReferralStatus.ACTIVE, BigDecimal("5.00")))
        given(referralQueryService.getInvites(user)).willReturn(invites)

        assertThat(controller.invites(authentication)).isEqualTo(invites)
    }

    @Test
    fun historyDelegatesToTheQueryService() {
        stubUser()
        val history = listOf(ReferralHistoryEntryDto("pawn_stars99", BigDecimal("5.00"), ReferralAccrualState.PAID, 1L))
        given(referralQueryService.getHistory(user)).willReturn(history)

        assertThat(controller.history(authentication)).isEqualTo(history)
    }

    @Test
    fun setPrivacyUpdatesThenReturnsTheFreshSummary() {
        stubUser()
        given(referralQueryService.getSummary(user)).willReturn(summary)

        val result = controller.setPrivacy(authentication, ReferralPrivacyDto(LeaderboardPrivacy.ANON))

        verify(referralService).setLeaderboardPrivacy(user, LeaderboardPrivacy.ANON)
        assertThat(result).isEqualTo(summary)
    }

    @Test
    fun leaderboardDelegatesToTheQueryService() {
        stubUser()
        val board = ReferralLeaderboardDto(entries = emptyList(), privacy = LeaderboardPrivacy.HIDDEN, me = null)
        given(referralQueryService.getLeaderboard(user)).willReturn(board)

        assertThat(controller.leaderboard(authentication)).isEqualTo(board)
    }

    @Test
    fun claimDelegatesToTheService() {
        stubUser()

        controller.claim(authentication, ReferralClaimDto("WINGED004"))

        verify(referralService).attribute(user, "WINGED004")
    }

    @Test
    fun previewReturnsTheCodeOwner() {
        val preview = ReferralPreviewDto("WINGED004", "winged004", BigDecimal("3.00"))
        given(referralQueryService.getPreview("WINGED004")).willReturn(preview)

        assertThat(controller.preview("WINGED004")).isEqualTo(preview)
    }

    @Test
    fun previewOfAnUnknownCodeIs404() {
        given(referralQueryService.getPreview("NOPE")).willReturn(null)

        assertThatThrownBy { controller.preview("NOPE") }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun visitPassesTheRequestFingerprintToTheService() {
        val request = mock(HttpServletRequest::class.java)
        given(request.remoteAddr).willReturn("203.0.113.1")
        given(request.getHeader("User-Agent")).willReturn("Mozilla/5.0")

        controller.visit("WINGED004", request)

        verify(referralService).recordVisit("WINGED004", "203.0.113.1", "Mozilla/5.0")
    }
}
