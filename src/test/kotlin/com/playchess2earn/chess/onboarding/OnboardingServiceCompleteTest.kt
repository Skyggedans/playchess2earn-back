package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.onboarding.dto.OnboardingCompleteRequest
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.settings.UserSettingsService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.copy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication

/**
 * The finish step writes the user twice -- the seeded headline, then the
 * onboarding stamp -- and the second write must be made from the user the
 * first one returned. It used to be made from the principal loaded at
 * authentication time, whose `rating` still held the pre-seed default; that
 * copy merged the old rating back over the one just seeded, and every
 * imported rating was lost at the moment onboarding said it was done.
 */
class OnboardingServiceCompleteTest {
    private val linkedAccountRepository = mock(LinkedChessAccountRepository::class.java)
    private val ratingService = mock(RatingService::class.java)
    private val userSettingsService = mock(UserSettingsService::class.java)
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service = OnboardingService(linkedAccountRepository, ratingService, userSettingsService, userService)

    /** The principal as the JWT filter loaded it: default rating, not yet onboarded. */
    private val principal = User(id = 7L, email = "u7@example.com", nickname = "u7", roles = listOf(UserRole.USER), rating = 1500)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `the onboarding stamp is written onto the user the seed returned`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(principal)
        given(linkedAccountRepository.findAllByUserId(7L)).willReturn(emptyList())
        // What the seed persisted: the same user with the headline in place.
        given(ratingService.seed(nn(any()), nn(any()), anyInt())).willReturn(principal.copy(rating = 1600))

        service.complete(authentication, OnboardingCompleteRequest(selfAssessedLevel = StrengthLevel.CLUB))

        val stamped = ArgumentCaptor.forClass(User::class.java)
        verify(userService).markOnboarded(nn(stamped.capture()), nn(any()))
        assertThat(stamped.value.rating).isEqualTo(1600)
    }

    @Test
    fun `without a seed the stamp is written onto the principal as loaded`() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(principal)
        given(linkedAccountRepository.findAllByUserId(7L)).willReturn(emptyList())

        service.complete(authentication, OnboardingCompleteRequest())

        verify(ratingService, never()).seed(nn(any()), nn(any()), anyInt())
        val stamped = ArgumentCaptor.forClass(User::class.java)
        verify(userService).markOnboarded(nn(stamped.capture()), nn(any()))
        assertThat(stamped.value.rating).isEqualTo(1500)
    }
}
