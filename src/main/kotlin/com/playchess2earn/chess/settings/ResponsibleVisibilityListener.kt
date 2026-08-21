package com.playchess2earn.chess.settings

import com.playchess2earn.chess.shared.event.SelfExclusionStartedEvent
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component

/**
 * Takes a self-excluded player out of view.
 *
 * The exclusion dialog promises the profile is hidden and the emails stop.
 * This is the honest half of that: challenges, messages and online presence go
 * to NOBODY, and every email category is switched off except payout
 * confirmations — which the same dialog explicitly carves out.
 *
 * What it does NOT do, and what the copy must therefore not claim: remove the
 * profile page, the leaderboard row or the game history. There is no
 * `hidden_at` on a user and no visibility concept in `player`, `follow`, `seo`
 * or `spectator`, so hiding those is a separate piece of work rather than
 * something to fake here.
 *
 * Lives in `settings` because settings owns these switches; it arrives as an
 * event so `responsible` never has to import them.
 */
@Component
class ResponsibleVisibilityListener(
    private val userSettingsRepository: UserSettingsRepository,
) {
    // No @Transactional of its own: @ApplicationModuleListener already carries
    // `@Transactional(propagation = REQUIRES_NEW)`, and adding a plain one on
    // top overrides it with REQUIRED — which Spring refuses outright on a
    // @TransactionalEventListener, taking the whole application context down at
    // startup. There is no @SpringBootTest in this suite to catch that.
    @ApplicationModuleListener
    fun onSelfExclusionStarted(event: SelfExclusionStartedEvent) {
        // Create the row first if it has never been written: a player who never
        // opened Settings still has a profile to withdraw.
        if (userSettingsRepository.findByUserId(event.userId) == null) {
            userSettingsRepository.save(UserSettings(userId = event.userId))
        }

        userSettingsRepository.withdrawFromView(event.userId)
    }
}
