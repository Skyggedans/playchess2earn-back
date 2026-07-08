package com.playchess2earn.chess.settings

import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.user.UserChallengePolicyProvider
import org.springframework.stereotype.Component


/**
 * Supplies the `user` module's challenge-privacy policy from stored settings,
 * so `user` stays free of a dependency on `settings` (inverting a module
 * cycle). A missing settings row defaults to [AudiencePolicy.EVERYONE].
 */
@Component
class UserChallengePolicyAdapter(
    private val userSettingsRepository: UserSettingsRepository,
) : UserChallengePolicyProvider {
    override fun challengePolicyFor(userId: Long): AudiencePolicy =
        userSettingsRepository.findByUserId(userId)?.challengePolicy ?: AudiencePolicy.EVERYONE
}
