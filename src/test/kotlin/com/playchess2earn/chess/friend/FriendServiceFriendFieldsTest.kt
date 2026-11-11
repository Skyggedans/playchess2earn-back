package com.playchess2earn.chess.friend

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher

/**
 * What a friend's row is told about the friend.
 *
 * The client draws the row the mockup draws: a title beside the nickname, and a
 * Challenge button it must be able to gate. Both were missing from the wire —
 * `User.title` was already stored and simply not carried, and the challenge
 * policy was reachable from the settings rows this query already loads for the
 * presence check, so neither costs a request.
 */
class FriendServiceFriendFieldsTest {
    private val friendRepository = mock(FriendRepository::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val onlinePresenceService = mock(OnlinePresenceService::class.java)
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)

    private val service =
        FriendService(
            friendRepository = friendRepository,
            userRepository = mock(UserRepository::class.java),
            gameRepository = gameRepository,
            onlinePresenceService = onlinePresenceService,
            userSettingsRepository = userSettingsRepository,
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            userBlockRepository = mock(UserBlockRepository::class.java),
        )

    private val owner = user(1L, "owner", title = null)
    private val titled = user(2L, "grandmaster", title = "GM")

    private fun user(
        id: Long,
        nickname: String,
        title: String?,
    ) = User(
        id = id,
        email = "$nickname@example.test",
        nickname = nickname,
        rating = 1600,
        title = title,
        roles = listOf(UserRole.USER),
    )

    private fun settings(
        userId: Long,
        challengePolicy: AudiencePolicy,
    ) = UserSettings(
        userId = userId,
        challengePolicy = challengePolicy,
    )

    private fun stubOneFriend(settings: List<UserSettings>) {
        given(friendRepository.findAcceptedFor(owner.id!!))
            .willReturn(listOf(Friendship(id = 10L, requester = owner, addressee = titled, status = FriendshipStatus.ACCEPTED)))
        given(gameRepository.findGamesForPlayers(listOf(titled.id!!), GameStatus.entries.filter { it.isInProgress }))
            .willReturn(emptyList())
        given(onlinePresenceService.onlineUserIds()).willReturn(emptySet())
        given(userSettingsRepository.findByUserIdIn(listOf(titled.id!!))).willReturn(settings)
    }

    @Test
    fun `a friend's row carries their title`() {
        stubOneFriend(listOf(settings(titled.id!!, AudiencePolicy.EVERYONE)))

        val friends = service.getFriends(userId = owner.id!!, viewerId = owner.id)

        assertThat(friends)
            .singleElement()
            .extracting { it.title }
            .isEqualTo("GM")
    }

    @Test
    fun `a friend's row carries their challenge policy`() {
        stubOneFriend(listOf(settings(titled.id!!, AudiencePolicy.FRIENDS)))

        val friends = service.getFriends(userId = owner.id!!, viewerId = owner.id)

        assertThat(friends)
            .singleElement()
            .extracting { it.challengePolicy }
            .isEqualTo(AudiencePolicy.FRIENDS)
    }

    @Test
    fun `a friend with no settings row is open to challenges, as the rest of the app assumes`() {
        stubOneFriend(emptyList())

        val friends = service.getFriends(userId = owner.id!!, viewerId = owner.id)

        assertThat(friends)
            .singleElement()
            .extracting { it.challengePolicy }
            .isEqualTo(AudiencePolicy.EVERYONE)
    }

    /**
     * The policy comes out of the settings rows the presence check already
     * loads. A second read here would be a query per profile view.
     */
    @Test
    fun `neither field costs another settings read`() {
        stubOneFriend(listOf(settings(titled.id!!, AudiencePolicy.FRIENDS)))

        service.getFriends(userId = owner.id!!, viewerId = owner.id)

        verify(userSettingsRepository, times(1)).findByUserIdIn(listOf(titled.id!!))
    }
}
