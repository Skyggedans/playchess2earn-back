package com.playchess2earn.chess.referral.dto

import com.playchess2earn.chess.referral.LeaderboardPrivacy
import com.playchess2earn.chess.referral.ReferralAccrualState
import com.playchess2earn.chess.referral.ReferralStatus
import jakarta.validation.constraints.NotBlank
import java.math.BigDecimal


/**
 * Everything the Referrals tab needs above the fold: the invite, the funnel and
 * the reward split. [link] is built server-side from `ReferralProperties`, so
 * every client shares one notion of the public origin.
 *
 * [invitedCount] is `max(visits, joined)` — a friend who typed the code by hand
 * never opened the link, and a funnel whose second stage exceeds its first is
 * worse than an approximate one.
 */
data class ReferralSummaryDto(
    val code: String,
    val link: String,
    val referrerReward: BigDecimal,
    val friendBonus: BigDecimal,
    val invitedCount: Long,
    val joinedCount: Long,
    val activeCount: Long,
    val available: BigDecimal,
    val clearing: BigDecimal,
    val earnedTotal: BigDecimal,
    val leaderboardPrivacy: LeaderboardPrivacy,
)

/** One person you invited. [joinedAt] is epoch millis; [reward] is null until they turn ACTIVE. */
data class ReferralInviteDto(
    val nickname: String,
    val joinedAt: Long,
    val status: ReferralStatus,
    val reward: BigDecimal?,
)

/** One accrual in the reward log. [at] is epoch millis. */
data class ReferralHistoryEntryDto(
    val nickname: String,
    val amount: BigDecimal,
    val state: ReferralAccrualState,
    val at: Long,
)

/** [nickname] and [region] are null for anonymised rows that are not the caller's own. */
data class ReferralLeaderboardEntryDto(
    val rank: Int,
    val nickname: String?,
    val region: String?,
    val activeCount: Long,
    val earned: BigDecimal,
    val isMe: Boolean,
)

/** [me] carries the caller's row when they rank outside [entries]; null when hidden or unranked. */
data class ReferralLeaderboardDto(
    val entries: List<ReferralLeaderboardEntryDto>,
    val privacy: LeaderboardPrivacy,
    val me: ReferralLeaderboardEntryDto?,
)

/** The public face of a code, for the `/join/{code}` landing. */
data class ReferralPreviewDto(
    val code: String,
    val referrerNickname: String,
    val friendBonus: BigDecimal,
)

data class ReferralClaimDto(
    @field:NotBlank
    val code: String,
)

data class ReferralPrivacyDto(
    val leaderboardPrivacy: LeaderboardPrivacy,
)
