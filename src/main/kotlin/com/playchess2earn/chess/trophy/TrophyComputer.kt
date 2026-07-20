package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.friend.FriendRepository
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.referral.ReferralRepository
import com.playchess2earn.chess.referral.ReferralStatus
import com.playchess2earn.chess.reputation.ReputationEventRepository
import com.playchess2earn.chess.tribunal.TribunalModeratorService
import com.playchess2earn.chess.user.User
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong


/** What a user has achieved on one trophy: the raw progress, plus its rival. */
data class TrophyMeasurement(
    val have: Long,
    val rival: String? = null,
    /** Set only when this user in particular cannot progress; see [TrophyLock]. */
    val lock: TrophyLock? = null,
)

/**
 * Turns a user's history into a raw progress number per trophy. The only place
 * that knows what a trophy *means*; [TrophyCatalog] holds what it takes to earn
 * one, and neither knows about the other's job.
 *
 * Statically locked trophies (tournaments, the wallet-dependent ones, Giant
 * Slayer) never reach here — [TrophyService] short-circuits them to zero.
 */
@Component
class TrophyComputer(
    private val metricsRepository: TrophyMetricsRepository,
    private val userRatingRepository: UserRatingRepository,
    private val friendRepository: FriendRepository,
    private val referralRepository: ReferralRepository,
    private val reputationEventRepository: ReputationEventRepository,
    private val moderatorService: TribunalModeratorService,
) {
    fun measure(user: User, key: TrophyKey): TrophyMeasurement {
        val userId = user.id ?: return TrophyMeasurement(have = 0)

        return when (key) {
            TrophyKey.CLIMBER -> TrophyMeasurement(have = peakRating(userId))
            TrophyKey.STREAK -> TrophyMeasurement(
                have = metricsRepository.longestWinStreak(userId, FINISHED),
            )

            TrophyKey.MARATHON -> TrophyMeasurement(
                have = metricsRepository.ratedGamesPlayed(userId, FINISHED),
            )

            TrophyKey.ALL_ROUNDER -> TrophyMeasurement(have = variantsPlayed(userId))
            TrophyKey.NIGHT_OWL -> TrophyMeasurement(
                have = metricsRepository.lateNightGames(userId, FINISHED),
            )

            TrophyKey.FIRST_CASH -> TrophyMeasurement(
                have = metricsRepository.stakedGamesWon(userId, FINISHED),
            )

            TrophyKey.CIRCLE -> TrophyMeasurement(
                have = friendRepository.findAcceptedFriendIds(userId).size.toLong(),
            )

            TrophyKey.DUO -> TrophyMeasurement(have = friendGames(userId))
            TrophyKey.RIVALRY -> rivalry(userId)
            TrophyKey.RECRUITER -> TrophyMeasurement(
                have = referralRepository.countByReferrerIdAndStatus(userId, ReferralStatus.ACTIVE),
            )

            TrophyKey.CLEAN_HANDS -> TrophyMeasurement(have = cleanDays(user, userId))
            TrophyKey.GOOD_SPORT -> TrophyMeasurement(
                have = metricsRepository.goodGamesAfterLoss(userId, FINISHED),
            )

            TrophyKey.JUROR -> juror(user, userId)

            // Statically locked in the catalog; never measured.
            TrophyKey.GIANT_KILLER,
            TrophyKey.HIGH_ROLLER,
            TrophyKey.COMEBACK,
            TrophyKey.DEBUT,
            TrophyKey.PODIUM,
            TrophyKey.CHAMPION,
                -> TrophyMeasurement(have = 0)
        }
    }

    /**
     * The user's best rating ever, across every category they have played.
     *
     * The `gamesCount > 0` filter is load-bearing: [com.playchess2earn.chess.rating.UserRating.peak]
     * defaults to 1500, which is already the bronze target — without it a brand
     * new account is handed the tier for free.
     */
    private fun peakRating(userId: Long): Long = userRatingRepository
        .findAllByUserId(userId)
        .filter { it.gamesCount > 0 }
        .maxOfOrNull { it.peak }
        ?.roundToLong()
        ?: 0L

    private fun variantsPlayed(userId: Long): Long = userRatingRepository
        .findAllByUserId(userId)
        .filter { it.gamesCount > 0 }
        .distinctBy { it.variant }
        .size
        .toLong()

    /** Postgres rejects an empty `in ()`, so a friendless user never queries. */
    private fun friendGames(userId: Long): Long {
        val friendIds = friendRepository.findAcceptedFriendIds(userId)

        if (friendIds.isEmpty()) return 0

        return metricsRepository.gamesAgainstFriends(userId, friendIds, FINISHED)
    }

    private fun rivalry(userId: Long): TrophyMeasurement {
        val top = metricsRepository.topRival(userId, FINISHED).firstOrNull()
            ?: return TrophyMeasurement(have = 0)

        return TrophyMeasurement(have = top.games, rival = top.nickname)
    }

    /**
     * Days since the last penalty, or since the account was created for a user
     * who has never had one. This is the trophy that grows with no event to hook
     * — the read path's TTL is what keeps it moving.
     */
    private fun cleanDays(user: User, userId: Long): Long {
        val lastPenalty = reputationEventRepository
            .findFirstByUserIdAndDeltaLessThanOrderByCreatedAtDesc(userId, 0)
            ?.createdAt
            ?.toInstant()

        val since = lastPenalty ?: user.createdAt?.toInstant() ?: return 0

        return ChronoUnit.DAYS.between(since, Instant.now()).coerceAtLeast(0)
    }

    /**
     * Cases reviewed, but only while the moderator's accuracy holds at 85%+ —
     * the trophy is "review cases *well*", so it can be lost as well as gained.
     * Non-moderators see it locked rather than sitting at a permanent zero.
     */
    private fun juror(user: User, userId: Long): TrophyMeasurement {
        if (!moderatorService.isModerator(userId)) {
            return TrophyMeasurement(have = 0, lock = TrophyLock.MODERATOR_ONLY)
        }

        val accuracy = moderatorService.accuracyPct(user.nickname) ?: 0

        if (accuracy < MIN_JUROR_ACCURACY_PCT) return TrophyMeasurement(have = 0)

        return TrophyMeasurement(have = moderatorService.reviewedCount(user.nickname).toLong())
    }

    private companion object {
        val FINISHED = GameStatus.FINISHED.map { it.name }

        const val MIN_JUROR_ACCURACY_PCT = 85
    }
}
