package com.playchess2earn.chess.settings

import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.playchess2earn.chess.settings.dto.ChannelPrefsDto
import com.playchess2earn.chess.settings.dto.NotificationPrefsDto
import com.playchess2earn.chess.settings.dto.UserSettingsDto
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.security.core.Authentication

/**
 * "Spectators can see me" (EG-639): one switch per player over their camera,
 * microphone and screen together, off until the player turns it on.
 */
class UserSettingsServiceTest {
    private val repository = mock(UserSettingsRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val authentication = mock(Authentication::class.java)

    private val service = UserSettingsService(repository, userService)

    private val player = User(id = 7L, email = "u7@example.com", nickname = "u7", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        given(userService.getAuthenticatedUser(authentication)).willReturn(player)
        given(repository.save(nn(any<UserSettings>()))).willAnswer { it.arguments[0] }
    }

    /** The whole settings object, as the client autosaves it. */
    private fun settings(
        showToSpectators: Boolean,
        showInPromoWinners: Boolean = false,
    ): UserSettingsDto {
        val channel = ChannelPrefsDto(push = true, email = false)

        return UserSettingsDto(
            premove = true,
            autoQueen = false,
            confirmResign = true,
            moveSounds = true,
            pieceSet = "cburnett",
            boardTheme = "brown",
            challengePolicy = AudiencePolicy.EVERYONE,
            messagePolicy = AudiencePolicy.FRIENDS,
            onlineVisibility = AudiencePolicy.FRIENDS,
            showRatings = true,
            notifications =
                NotificationPrefsDto(
                    yourMove = channel,
                    friendChallenges = channel,
                    friendsSocial = channel,
                    tournamentStarting = channel,
                    pairings = channel,
                    stakeSettled = channel,
                    depositsWithdrawals = channel,
                    tribunal = channel,
                ),
            weeklyDigest = false,
            showToSpectators = showToSpectators,
            showInPromoWinners = showInPromoWinners,
        )
    }

    @Test
    fun `a new player is hidden from spectators`() {
        given(repository.findByUserId(7L)).willReturn(null)

        val answered = service.getForCurrentUser(authentication)

        assertThat(answered.showToSpectators).isFalse()
    }

    @Test
    fun `a player who lets spectators see them is stored so`() {
        given(repository.findByUserId(7L)).willReturn(UserSettings(id = 3L, userId = 7L))

        val answered = service.update(authentication, settings(showToSpectators = true))

        val saved = ArgumentCaptor.forClass(UserSettings::class.java)
        verify(repository).save(nn(saved.capture()))
        assertThat(saved.value.showToSpectators).isTrue()
        assertThat(answered.showToSpectators).isTrue()
        // The name the client reads the switch by.
        assertThat(jacksonObjectMapper().writeValueAsString(answered)).contains("\"showToSpectators\":true")
    }

    @Test
    fun `a settings body that does not know the switch keeps it off`() {
        // What the client in production autosaves: every field but this one.
        // Built from a body with the switch on, so a default — not an echo —
        // is what reads back.
        val mapper = jacksonObjectMapper()
        val body = mapper.valueToTree<ObjectNode>(settings(showToSpectators = true))
        body.remove("showToSpectators")

        val read = mapper.treeToValue(body, UserSettingsDto::class.java)

        assertThat(read.showToSpectators).isFalse()
    }

    @Test
    fun `a player is masked in promotion winners until they opt in to being named`() {
        assertThat(UserSettings(userId = 7L).showInPromoWinners).isFalse()
        given(repository.findByUserId(7L)).willReturn(UserSettings(id = 3L, userId = 7L))

        val answered = service.update(authentication, settings(showToSpectators = false, showInPromoWinners = true))

        val saved = ArgumentCaptor.forClass(UserSettings::class.java)
        verify(repository).save(nn(saved.capture()))
        assertThat(saved.value.showInPromoWinners).isTrue()
        assertThat(answered.showInPromoWinners).isTrue()
        assertThat(jacksonObjectMapper().writeValueAsString(answered)).contains("\"showInPromoWinners\":true")
    }
}
