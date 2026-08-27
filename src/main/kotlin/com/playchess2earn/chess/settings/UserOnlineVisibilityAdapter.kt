package com.playchess2earn.chess.settings

import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.UserOnlineVisibilityProvider
import org.springframework.stereotype.Component


/**
 * Supplies the `user` module's online-status privacy policy from stored
 * settings, so `user` stays free of a dependency on `settings` (inverting a
 * module cycle).
 *
 * A missing settings row defaults to [AudiencePolicy.FRIENDS] — the same
 * default `PlayerService` and `FriendService` already apply, and the
 * conservative reading: an account that has never opened its privacy settings
 * has not agreed to tell strangers when it is at the board.
 */
@Component
class UserOnlineVisibilityAdapter(
    private val userSettingsRepository: UserSettingsRepository,
) : UserOnlineVisibilityProvider {
    override fun onlineVisibilityFor(userId: Long): AudiencePolicy =
        userSettingsRepository.findByUserId(userId)?.onlineVisibility ?: AudiencePolicy.FRIENDS
}
