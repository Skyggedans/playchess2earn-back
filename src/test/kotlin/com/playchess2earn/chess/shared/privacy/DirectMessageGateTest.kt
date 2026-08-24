package com.playchess2earn.chess.shared.privacy

import com.playchess2earn.chess.friend.DirectMessageAdapter
import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.friend.Friendship
import com.playchess2earn.chess.friend.FriendshipStatus
import com.playchess2earn.chess.settings.UserSettings
import com.playchess2earn.chess.settings.UserSettingsRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/**
 * Who may message whom.
 *
 * The default when a settings row does not exist is the load-bearing part:
 * FRIENDS, matching the entity, and NOT the EVERYONE that
 * `challengePolicyFor` uses — which would silently open every account that has
 * never opened Settings.
 */
class DirectMessageGateTest {
    private val userSettingsRepository = mock(UserSettingsRepository::class.java)
    private val friendRepository = mock(FriendRepository::class.java)

    private val adapter = DirectMessageAdapter(userSettingsRepository, friendRepository)

    private fun user(id: Long) =
        User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun policy(policy: AudiencePolicy?) {
        given(userSettingsRepository.findByUserId(anyLong()))
            .willReturn(policy?.let { UserSettings(userId = 2L, messagePolicy = it) })
    }

    private fun friends(areFriends: Boolean) {
        given(friendRepository.findEdge(anyLong(), anyLong()))
            .willReturn(
                if (areFriends) {
                    Friendship(
                        id = 1L,
                        requester = user(1L),
                        addressee = user(2L),
                        status = FriendshipStatus.ACCEPTED,
                    )
                } else {
                    null
                },
            )
    }

    @Test
    fun `an account with no settings row accepts friends only`() {
        policy(null)
        friends(false)

        assertThat(adapter.messageRefusal(1L, 2L)).isNotNull()

        friends(true)

        assertThat(adapter.messageRefusal(1L, 2L)).isNull()
    }

    @Test
    fun `EVERYONE means everyone`() {
        policy(AudiencePolicy.EVERYONE)
        friends(false)

        assertThat(adapter.messageRefusal(1L, 2L)).isNull()
    }

    @Test
    fun `NOBODY means nobody, friend or not`() {
        policy(AudiencePolicy.NOBODY)
        friends(true)

        assertThat(adapter.messageRefusal(1L, 2L)).isNotNull()
    }

    @Test
    fun `a pending friendship is not a friendship`() {
        policy(AudiencePolicy.FRIENDS)
        given(friendRepository.findEdge(anyLong(), anyLong())).willReturn(
            Friendship(id = 1L, requester = user(1L), addressee = user(2L), status = FriendshipStatus.PENDING),
        )

        assertThat(adapter.messageRefusal(1L, 2L)).isNotNull()
    }

    @Test
    fun `messaging yourself is not a thing`() {
        policy(AudiencePolicy.EVERYONE)

        assertThat(adapter.messageRefusal(1L, 1L)).isNotNull()
    }

    @Test
    fun `the refusal never says which setting the other person chose`() {
        policy(AudiencePolicy.NOBODY)
        friends(false)

        val nobody = adapter.messageRefusal(1L, 2L)

        policy(AudiencePolicy.FRIENDS)

        val friendsOnly = adapter.messageRefusal(1L, 2L)

        // One code for every reason: enumerating them would tell a stranger
        // what somebody's privacy setting is.
        assertThat(nobody?.code).isEqualTo(friendsOnly?.code)
    }
}
