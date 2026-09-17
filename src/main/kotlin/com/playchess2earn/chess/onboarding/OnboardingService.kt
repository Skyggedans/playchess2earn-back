package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.onboarding.dto.OnboardingCompleteRequest
import com.playchess2earn.chess.onboarding.dto.OnboardingStateDto
import com.playchess2earn.chess.rating.RatingService
import com.playchess2earn.chess.settings.UserSettingsService
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * Orchestrates the onboarding wizard's finish step: resolve a starting rating from
 * the (server-verified) linked account or the self-assessed level, seed it, persist
 * the recording defaults, and stamp onboarding as done. Everything the seed is
 * derived from is held server-side, so the client can never inject a rating number.
 */
@Service
class OnboardingService(
    private val linkedAccountRepository: LinkedChessAccountRepository,
    private val ratingService: RatingService,
    private val userSettingsService: UserSettingsService,
    private val userService: UserService,
) {
    fun getState(user: User): OnboardingStateDto {
        val userId = user.id ?: return OnboardingStateDto(completed = false, links = emptyList())

        val links =
            linkedAccountRepository
                .findAllByUserId(userId)
                .filter { it.status == LinkStatus.VERIFIED }
                .map { it.toDto() }

        return OnboardingStateDto(completed = user.onboardingCompletedAt != null, links = links)
    }

    @Transactional
    fun complete(
        authentication: Authentication,
        request: OnboardingCompleteRequest,
    ): OnboardingStateDto {
        val user = userService.getAuthenticatedUser(authentication)
        val userId = user.id ?: return OnboardingStateDto(completed = false, links = emptyList())

        val verifiedLinks =
            linkedAccountRepository
                .findAllByUserId(userId)
                .filter { it.status == LinkStatus.VERIFIED }

        // Only seed once — re-running complete (e.g. a retried request) must not
        // re-seed. A verified import overrides the self-assessed level.
        if (user.onboardingCompletedAt == null) {
            val importedSeed =
                verifiedLinks
                    .sortedBy { if (it.platform == LinkedPlatform.LICHESS) 0 else 1 }
                    .firstNotNullOfOrNull { RatingSeedConverter.fromExternal(it.platform, it.toExternalRatings()) }

            val seed = importedSeed ?: request.selfAssessedLevel?.let { RatingSeedConverter.fromLevel(it) }

            // The stamp below is a second write of the same user, so it is made
            // from the user the seed handed back: the principal still carries
            // the pre-seed rating, and a copy of it would merge that back over
            // the headline just seeded.
            val seeded =
                if (seed != null) {
                    val ratingsBySpeed = SEED_SPEEDS.associateWith { seed.bySpeed[it] ?: seed.primary }

                    ratingService.seed(user, ratingsBySpeed, seed.primary)
                } else {
                    user
                }

            userSettingsService.updateRecordingDefaults(authentication, request.recordCamera, request.recordScreen)
            // The stamped User is not needed: nothing after this chains on it.
            val _ = userService.markOnboarded(seeded, Date())
        }

        return OnboardingStateDto(
            completed = true,
            links = verifiedLinks.map { it.toDto() },
        )
    }

    companion object {
        /** The standard-variant speed ladders a seed is written across. */
        private val SEED_SPEEDS = listOf(Speed.BULLET, Speed.BLITZ, Speed.RAPID, Speed.CLASSICAL)
    }
}
