package com.playchess2earn.chess.user

import com.playchess2earn.chess.shared.privacy.AudiencePolicy


/**
 * Supplies a user's challenge-privacy policy. The setting lives in the
 * `settings` module; this port lets the foundational `user` module read it
 * without depending on `settings` (the implementing adapter lives in
 * `settings`, which already depends on `user`).
 */
interface UserChallengePolicyProvider {
    fun challengePolicyFor(userId: Long): AudiencePolicy
}
