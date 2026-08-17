package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.collusion.dto.AccountLinkClusterDto
import com.playchess2earn.chess.collusion.dto.AccountLinkDto
import com.playchess2earn.chess.collusion.dto.ClusterMemberDto
import com.playchess2earn.chess.collusion.dto.CollusionFindingDto
import com.playchess2earn.chess.collusion.dto.CollusionPairDossierDto
import com.playchess2earn.chess.collusion.dto.SuppressedAddressDto
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.UserRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The admin read model for collusion findings.
 *
 * Shows the working, not a score: every measurement appears beside the sample
 * size it came from, and a term that could not be computed says why rather than
 * appearing as a zero. An admin about to end somebody's account has to be able
 * to disagree with the detector, and they cannot disagree with a number they
 * cannot see behind.
 */
@Service
class CollusionQueryService(
    private val findingRepository: CollusionFindingRepository,
    private val linkRepository: AccountLinkRepository,
    private val clusterRepository: AccountLinkClusterRepository,
    private val memberRepository: AccountLinkClusterMemberRepository,
    private val addressRepository: CollusionAddressRepository,
    private val userRepository: UserRepository,
    private val moneyProperties: MoneyProperties,
) {
    @Transactional(readOnly = true)
    fun findings(status: CollusionFindingStatus): List<CollusionFindingDto> =
        findingRepository.findAllByStatusOrderByCreatedAtDesc(status).map(::toDto)

    @Transactional(readOnly = true)
    fun pairDossier(findingId: Long): CollusionPairDossierDto {
        val finding = load(findingId)

        val a = finding.userAId
        val b = finding.userBId

        val links =
            if (a != null && b != null) {
                linkRepository
                    .findAllByUserAIdOrUserBId(a, b)
                    .filter { pairMatches(it, a, b) }
                    .map(::toLinkDto)
            } else {
                emptyList()
            }

        return CollusionPairDossierDto(
            finding = toDto(finding),
            boards = finding.boards,
            distinctGames = finding.distinctGames,
            concentration = finding.concentration,
            challengeShare = finding.challengeShare,
            resultZ = finding.resultZ,
            drawShare = finding.drawShare,
            throwZ = finding.throwZ,
            acplInPair = finding.acplInPair,
            acplBaseline = finding.acplBaseline,
            baselineRounds = finding.baselineRounds,
            netFlowUsd = finding.netFlowUsd,
            netFlowRatio = finding.netFlowRatio,
            moneyNote = moneyNote(),
            linkWeight = finding.linkWeight,
            links = links,
        )
    }

    @Transactional(readOnly = true)
    fun cluster(clusterId: Long): AccountLinkClusterDto {
        val cluster =
            clusterRepository
                .findById(clusterId)
                .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No cluster with id $clusterId") }

        val members = memberRepository.findAllByClusterId(clusterId)
        val memberIds = members.map { it.userId }.toSet()

        val links =
            linkRepository
                .findAll()
                .filter { it.userAId in memberIds && it.userBId in memberIds }
                .map(::toLinkDto)

        return AccountLinkClusterDto(
            id = clusterId,
            size = cluster.size,
            status = cluster.status.name,
            topWeight = cluster.topWeight,
            members =
                members.map {
                    ClusterMemberDto(
                        userId = it.userId,
                        nickname = userRepository.findById(it.userId).orElse(null)?.nickname,
                    )
                },
            links = links,
            // Shown alongside the cluster on purpose: "which addresses did we
            // deliberately not use, and why" is part of reading it honestly.
            suppressedAddresses =
                addressRepository.findAllBySuppressedTrue().map {
                    SuppressedAddressDto(
                        network = it.network.name,
                        kind = it.kind.name,
                        address = it.address,
                        degree = it.degree,
                        note = it.note,
                    )
                },
        )
    }

    fun load(findingId: Long): CollusionFinding =
        findingRepository
            .findById(findingId)
            .orElseThrow { ApiException(HttpStatus.NOT_FOUND, "No finding with id $findingId") }

    private fun pairMatches(
        link: AccountLink,
        a: Long,
        b: Long,
    ): Boolean = (link.userAId == a && link.userBId == b) || (link.userAId == b && link.userBId == a)

    private fun moneyNote(): String? =
        if (moneyProperties.enforce) {
            null
        } else {
            "Money enforcement is off, so no settlement rows exist and the money terms are absent rather than zero"
        }

    private fun toLinkDto(link: AccountLink) =
        AccountLinkDto(
            source = link.source.name,
            title = link.source.title,
            weight = link.weight,
            detailValue = link.detailValue,
            detailDegree = link.detailDegree,
            suppressed = link.suppressed,
            evidence = link.evidence,
        )

    private fun toDto(finding: CollusionFinding) =
        CollusionFindingDto(
            id = finding.id!!,
            type = finding.type,
            status = finding.status,
            createdAt = finding.createdAt?.time,
            nickname = finding.nickname,
            opponentNickname = finding.opponentNickname,
            gameId = finding.gameId,
            roundNumber = finding.roundNumber,
            stake = finding.stake,
            risk = finding.risk,
            reason = finding.reason,
            moneyEnforced = moneyProperties.enforce,
            modelVersion = finding.modelVersion,
        )
}
