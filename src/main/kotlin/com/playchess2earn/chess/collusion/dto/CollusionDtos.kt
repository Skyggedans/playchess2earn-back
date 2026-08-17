package com.playchess2earn.chess.collusion.dto

import com.playchess2earn.chess.collusion.CollusionFindingStatus
import com.playchess2earn.chess.collusion.CollusionFindingType
import java.math.BigDecimal

/**
 * A finding as an admin sees it.
 *
 * **Admin-only.** Nothing in this package may reach the Tribunal panel: the
 * linkage evidence behind a collusion finding is crypto addresses, IP addresses
 * and browser strings, and Tribunal moderators are ordinary players.
 */
data class CollusionFindingDto(
    val id: Long,
    val type: CollusionFindingType,
    val status: CollusionFindingStatus,
    val createdAt: Long?,
    val nickname: String?,
    val opponentNickname: String?,
    val gameId: String?,
    val roundNumber: Int?,
    val stake: BigDecimal?,
    val risk: Double?,
    val reason: String?,
    /** False while `money.enforce` is off, so a null money term reads correctly. */
    val moneyEnforced: Boolean,
    val modelVersion: Int,
)

/** Every measurement behind a pair finding, with the sample size beside it. */
data class CollusionPairDossierDto(
    val finding: CollusionFindingDto,
    val boards: Int?,
    val distinctGames: Int?,
    val concentration: Double?,
    val challengeShare: Double?,
    val resultZ: Double?,
    val drawShare: Double?,
    val throwZ: Double?,
    val acplInPair: Int?,
    val acplBaseline: Int?,
    val baselineRounds: Int?,
    val netFlowUsd: BigDecimal?,
    val netFlowRatio: Double?,
    /** Why the money terms are null, when they are. */
    val moneyNote: String?,
    val linkWeight: Double?,
    val links: List<AccountLinkDto>,
)

/**
 * One reason two accounts were linked, including the shared value itself.
 *
 * [detailValue] is the raw address or IP. It is here because an admin deciding
 * somebody's account has to see *why*, and nowhere else for the same reason.
 */
data class AccountLinkDto(
    val source: String,
    val title: String,
    val weight: Double,
    val detailValue: String,
    val detailDegree: Int,
    val suppressed: Boolean,
    val evidence: String?,
)

data class AccountLinkClusterDto(
    val id: Long,
    val size: Int,
    val status: String,
    val topWeight: Double?,
    val members: List<ClusterMemberDto>,
    val links: List<AccountLinkDto>,
    /** Addresses deliberately not used, and why — the suppression is auditable. */
    val suppressedAddresses: List<SuppressedAddressDto>,
)

data class ClusterMemberDto(
    val userId: Long,
    val nickname: String?,
)

data class SuppressedAddressDto(
    val network: String,
    val kind: String,
    val address: String,
    val degree: Int,
    val note: String?,
)

/** An admin's decision on a finding. */
data class CollusionReviewRequest(
    val reason: String? = null,
)

/** What opening cases from a finding produced. */
data class CollusionCasesOpenedDto(
    val findingId: Long,
    val caseIds: List<Long>,
    /**
     * Stated back to the caller because it is easy to forget: the cases are
     * heard by independently drawn panels voting blind, so they can disagree.
     */
    val note: String,
)
