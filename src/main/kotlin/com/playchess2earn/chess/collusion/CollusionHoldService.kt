package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Whether an account's payouts should wait for a human.
 *
 * The cluster clause is the point of having a cluster at all: money leaving
 * through a linked account is the same money. Holding only the named account
 * while its partner cashes out would be a hold in name.
 */
@Service
class CollusionHoldService(
    private val findingRepository: CollusionFindingRepository,
    private val memberRepository: AccountLinkClusterMemberRepository,
    private val properties: CollusionProperties,
    private val antiCheat: AntiCheatProperties,
) {
    @Transactional(readOnly = true)
    fun isUnderReview(userId: Long): Boolean {
        if (!antiCheat.enabled || !properties.enabled) return false

        if (hasOpenFinding(userId)) return true

        return clusterPeers(userId).any { hasOpenFinding(it) }
    }

    private fun hasOpenFinding(userId: Long): Boolean =
        findingRepository.existsByStatusAndUserId(CollusionFindingStatus.OPEN, userId) ||
            findingRepository.existsByStatusAndUserAId(CollusionFindingStatus.OPEN, userId) ||
            findingRepository.existsByStatusAndUserBId(CollusionFindingStatus.OPEN, userId)

    /**
     * Everybody the graph puts in the same cluster, excluding the account itself.
     *
     * A suppressed or oversize cluster is still walked here on purpose: those are
     * refused as *findings* because they are probably infrastructure, but the
     * question being asked at a payout is softer — wait for a human — and the
     * cost of waiting is much lower than the cost of paying out wrongly.
     */
    private fun clusterPeers(userId: Long): List<Long> =
        memberRepository
            .findAllByUserId(userId)
            .flatMap { memberRepository.findAllByClusterId(it.clusterId) }
            .map { it.userId }
            .filter { it != userId }
            .distinct()
}
