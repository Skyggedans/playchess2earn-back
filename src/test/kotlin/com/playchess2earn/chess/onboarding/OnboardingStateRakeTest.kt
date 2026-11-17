package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.onboarding.dto.OnboardingCompleteRequest
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.settings.UserSettingsService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.copy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.security.core.Authentication
import java.math.BigDecimal
import java.util.Date

/**
 * The onboarding money step draws a stake, its pot, the platform's cut and the
 * payout. It used to hardcode every figure, and they disagreed with each other
 * and with the rate the server settles at. The state the wizard already reads
 * now carries that rate, in basis points, so the client computes every figure
 * from one example stake and the one rate that is actually charged.
 */
class OnboardingStateRakeTest {
    private val linkedAccountRepository = mock(LinkedChessAccountRepository::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userSettingsService = mock(UserSettingsService::class.java)
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service =
        OnboardingService(
            linkedAccountRepository,
            ratingService,
            userSettingsService,
            userService,
            MoneyProperties(settlementRake = BigDecimal("0.07")),
        )

    private val user = User(id = 7L, email = "u7@example.com", nickname = "u7", roles = listOf(UserRole.USER), rating = 1500)

    @Test
    fun `the onboarding state must carry the configured settlement rake in basis points`() {
        given(linkedAccountRepository.findAllByUserId(7L)).willReturn(emptyList())

        assertThat(service.getState(user).settlementRakeBps).isEqualTo(700)
    }

    @Test
    fun `the state the finish step returns must carry the rake too`() {
        // Already onboarded, so the finish step only reads and answers.
        val onboarded = user.copy(onboardingCompletedAt = Date())

        given(userService.getAuthenticatedUser(authentication)).willReturn(onboarded)
        given(linkedAccountRepository.findAllByUserId(7L)).willReturn(emptyList())

        assertThat(service.complete(authentication, OnboardingCompleteRequest()).settlementRakeBps).isEqualTo(700)
    }

    @Test
    fun `the rake must reach the wire as settlementRakeBps`() {
        given(linkedAccountRepository.findAllByUserId(7L)).willReturn(emptyList())

        val json = ObjectMapper().readTree(ObjectMapper().writeValueAsString(service.getState(user)))

        assertThat(json.get("settlementRakeBps").asInt()).isEqualTo(700)
    }
}
