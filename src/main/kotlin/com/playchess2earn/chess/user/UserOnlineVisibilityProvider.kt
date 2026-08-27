package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.privacy.AudiencePolicy


/**
 * Supplies a user's online-status privacy policy. The setting lives in the
 * `settings` module; this port lets the foundational `user` module read it
 * without depending on `settings` (the implementing adapter lives in
 * `settings`, which already depends on `user`).
 *
 * Sibling of [UserChallengePolicyProvider], and deliberately not a second
 * method on it: they answer different questions and default differently — an
 * unset challenge policy is EVERYONE, an unset online visibility is FRIENDS.
 */
interface UserOnlineVisibilityProvider {
    fun onlineVisibilityFor(userId: Long): AudiencePolicy
}
