package com.playchess2earn.chess.referral

import com.playchess2earn.chess.referral.dto.*
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

/**
 * Read side for the Referrals tab: the invite, the funnel, the reward split,
 * the accrual log and the monthly leaderboard.
 */
@Service
class ReferralQueryService(
    private val userRepository: UserRepository,
    private val referralService: ReferralService,
    private val referralCodeRepository: ReferralCodeRepository,
    private val referralRepository: ReferralRepository,
    private val referralVisitRepository: ReferralVisitRepository,
    private val properties: ReferralProperties,
) {
    @Transactional
    fun getSummary(user: User): ReferralSummaryDto {
        val referralCode = referralService.codeFor(user)
        val userId = requireNotNull(user.id)

        val joinedCount = referralRepository.countByReferrerId(userId)
        val activeCount = referralRepository.countByReferrerIdAndStatus(userId, ReferralStatus.ACTIVE)
        val visitCount = referralVisitRepository.countByCode(referralCode.code)

        val referrals = referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(userId)

        return ReferralSummaryDto(
            code = referralCode.code,
            link = linkFor(referralCode.code),
            referrerReward = properties.referrerReward,
            friendBonus = properties.friendBonus,
            // A friend who typed the code by hand never opened the link, so
            // joined can outrun visits. A funnel whose second stage exceeds its
            // first reads as a bug; clamp rather than show one.
            invitedCount = maxOf(visitCount, joinedCount),
            joinedCount = joinedCount,
            activeCount = activeCount,
            available = referrals.filter { it.isCredited() }.sumRewards(),
            clearing = referrals.filter { it.isClearing() }.sumRewards(),
            earnedTotal = referrals.sumRewards(),
            leaderboardPrivacy = referralCode.leaderboardPrivacy,
        )
    }

    @Transactional(readOnly = true)
    fun getInvites(user: User): List<ReferralInviteDto> =
        referralRepository
            .findAllByReferrerIdOrderByCreatedAtDesc(requireNotNull(user.id))
            .map { referral ->
                ReferralInviteDto(
                    nickname = referral.invitee.nickname,
                    joinedAt = referral.createdAt?.time ?: 0L,
                    status = referral.status,
                    reward = referral.rewardAmount,
                )
            }

    /**
     * The accrual log — one entry per activated referral, newest first. Only
     * ACTIVE referrals appear: a referral that has not paid out yet has nothing
     * to log.
     */
    @Transactional(readOnly = true)
    fun getHistory(user: User): List<ReferralHistoryEntryDto> =
        referralRepository
            .findAllByReferrerIdOrderByCreatedAtDesc(requireNotNull(user.id))
            .filter { it.status == ReferralStatus.ACTIVE }
            .sortedByDescending { it.activatedAt }
            .map { referral ->
                ReferralHistoryEntryDto(
                    nickname = referral.invitee.nickname,
                    amount = referral.rewardAmount ?: BigDecimal.ZERO,
                    state =
                        if (referral.isCredited()) {
                            ReferralAccrualState.PAID
                        } else {
                            ReferralAccrualState.CLEARING
                        },
                    at = referral.activatedAt?.time ?: 0L,
                )
            }

    /**
     * This month's ranking. HIDDEN referrers are absent entirely (the ranks
     * below them close up, as though they had never entered), ANON ones are
     * ranked but unnamed. The caller always sees their own row named, and it is
     * appended when they rank below the cut.
     *
     * Users and codes are batch-loaded rather than resolved per row: the ranking
     * is already a list, and a per-row lookup would make it a list of queries.
     */
    @Transactional
    fun getLeaderboard(user: User): ReferralLeaderboardDto {
        val userId = requireNotNull(user.id)
        val privacy = referralService.codeFor(user).leaderboardPrivacy

        val rows = referralRepository.leaderboardSince(monthStart())
        val referrerIds = rows.map { it.referrerId }

        val usersById = userRepository.findAllById(referrerIds).associateBy { it.id }
        val privacyById =
            referralCodeRepository
                .findAllByUserIdIn(referrerIds)
                .associate { it.user.id to it.leaderboardPrivacy }

        val ranked =
            rows
                .mapNotNull { row -> usersById[row.referrerId]?.let { row to it } }
                .filter { (row, _) -> privacyById[row.referrerId] != LeaderboardPrivacy.HIDDEN }
                .mapIndexed { index, (row, referrer) ->
                    val isMe = referrer.id == userId

                    ReferralLeaderboardEntryDto(
                        rank = index + 1,
                        // Your own row is always yours to see, whatever you've told
                        // everyone else to show.
                        nickname =
                            referrer.nickname
                                .takeUnless { !isMe && privacyById[row.referrerId] == LeaderboardPrivacy.ANON },
                        region = referrer.country,
                        activeCount = row.activeCount,
                        earned = row.earned,
                        isMe = isMe,
                    )
                }

        val top = ranked.take(properties.leaderboardSize)

        return ReferralLeaderboardDto(
            entries = top,
            privacy = privacy,
            me = ranked.firstOrNull { it.isMe }?.takeIf { entry -> top.none { it.rank == entry.rank } },
        )
    }

    @Transactional(readOnly = true)
    fun getPreview(code: String): ReferralPreviewDto? =
        referralCodeRepository.findByCode(code)?.let { referralCode ->
            ReferralPreviewDto(
                code = referralCode.code,
                referrerNickname = referralCode.user.nickname,
                friendBonus = properties.friendBonus,
            )
        }

    private fun linkFor(code: String): String = "${properties.publicBaseUrl.trimEnd('/')}/join/$code"

    private fun monthStart(): Date =
        Date.from(
            Instant
                .now()
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
                .withDayOfMonth(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant(),
        )
}

// A reward is "available" once it has been paid into the wallet ledger
// (credited_at stamped by the payout job); until then it is still clearing.
private fun Referral.isCredited(): Boolean = status == ReferralStatus.ACTIVE && creditedAt != null

private fun Referral.isClearing(): Boolean = status == ReferralStatus.ACTIVE && creditedAt == null

private fun List<Referral>.sumRewards(): BigDecimal =
    fold(BigDecimal.ZERO) { total, referral -> total + (referral.rewardAmount ?: BigDecimal.ZERO) }
