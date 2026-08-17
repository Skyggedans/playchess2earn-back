package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.fairplay.FairPlayReport
import com.playchess2earn.chess.fairplay.FairPlayReportRepository
import com.playchess2earn.chess.fairplay.Statistics
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import kotlin.math.abs

/**
 * Measures pairs of accounts for win-trading and records what it finds.
 *
 * Measures and records only. Turning a finding into a case is an admin's call —
 * the evidence includes account linkage, which a panel of ordinary players must
 * never be shown.
 */
@Service
class CollusionPairService(
    private val pairRepository: CollusionPairRepository,
    private val reportRepository: FairPlayReportRepository,
    private val linkRepository: AccountLinkRepository,
    private val findingRepository: CollusionFindingRepository,
    private val userRepository: UserRepository,
    private val signal: WinTradingSignal,
    private val properties: CollusionProperties,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(CollusionPairService::class.java)

    /** Scores every pair in the window; returns how many findings it recorded. */
    @Transactional
    fun scan(): Int {
        if (!antiCheat.enabled || !properties.enabled) return 0

        val since = Instant.now().minus(properties.window)

        val pairs =
            pairRepository.findPairs(
                statuses = CONCLUDED_STATUSES,
                since = since,
                minBoards = properties.pair.minBoards,
                limit = properties.pair.maxPairsPerScan,
            )

        if (pairs.isEmpty()) return 0

        val boardsByPlayer =
            pairRepository
                .findStakedBoardCounts(CONCLUDED_STATUSES, since)
                .associateBy({ it.getUserId() }, { it.getBoards() })

        val recorded = pairs.count { judge(it, boardsByPlayer, since) }

        if (recorded > 0) {
            log.info("Collusion pair scan recorded {} finding(s) across {} pair(s)", recorded, pairs.size)
        }

        return recorded
    }

    private fun judge(
        pair: PairAggregate,
        boardsByPlayer: Map<Long, Int>,
        since: Instant,
    ): Boolean {
        val metrics = measure(pair, boardsByPlayer, since)
        val outcome = signal.score(metrics)

        if (!outcome.qualifies) return false

        return record(metrics, outcome)
    }

    internal fun measure(
        pair: PairAggregate,
        boardsByPlayer: Map<Long, Int>,
        since: Instant,
    ): PairMetrics {
        val boards = pair.getBoards()
        val decisive = pair.getDecisiveBoards()

        // Attributed to whichever account won more, so the "dumper" is the other
        // one — and a coin flip is the null hypothesis, not a fixed ratio.
        val lowWins = pair.getLowWins()
        val dominantWins = maxOf(lowWins, decisive - lowWins)
        val dominantId = if (lowWins * 2 >= decisive) pair.getLowId() else pair.getHighId()
        val dumperId = if (dominantId == pair.getLowId()) pair.getHighId() else pair.getLowId()

        val resultZ =
            if (decisive > 0) Statistics.binomialZ(dominantWins, decisive, 0.5) else null

        val concentrationMin =
            listOfNotNull(
                shareOf(boards, boardsByPlayer[pair.getLowId()]),
                shareOf(boards, boardsByPlayer[pair.getHighId()]),
            ).minOrNull()

        val pairBoards = pairRepository.findPairBoards(pair.getLowId(), pair.getHighId(), CONCLUDED_STATUSES, since)
        val gameIds = pairBoards.map { it.getGameId() }.distinct()

        val quality = measureQuality(dumperId, pairBoards)
        val flow = measureFlow(dumperId, dominantId, gameIds, pair.getStakeSum())

        return PairMetrics(
            lowId = pair.getLowId(),
            highId = pair.getHighId(),
            boards = boards,
            distinctGames = pair.getDistinctGames(),
            concentrationMin = concentrationMin,
            challengeShare = if (boards > 0) pair.getChallengeBoards().toDouble() / boards else null,
            resultZ = resultZ,
            drawShare = if (boards > 0) pair.getDraws().toDouble() / boards else null,
            presumedDumperId = dumperId,
            throwZ = quality.throwZ,
            throwZLocal = quality.throwZLocal,
            acplInPair = quality.acplInPair,
            acplBaseline = quality.acplBaseline,
            baselineRounds = quality.baselineRounds,
            netFlowUsd = flow.first,
            netFlowRatio = flow.second,
            linkWeight = linkWeightOf(pair.getLowId(), pair.getHighId()),
        )
    }

    private fun shareOf(
        pairBoards: Int,
        totalBoards: Int?,
    ): Double? = totalBoards?.takeIf { it > 0 }?.let { pairBoards.toDouble() / it }

    private data class Quality(
        val throwZ: Double?,
        val throwZLocal: Double?,
        val acplInPair: Int?,
        val acplBaseline: Int?,
        val baselineRounds: Int,
    )

    /**
     * How much worse the presumed dumper played here than they play generally.
     *
     * The comparison is against their *own* record, which is what separates
     * throwing from simply being the weaker player: a weak player losing at
     * their normal average loss scores zero on the heaviest term in the model.
     */
    private fun measureQuality(
        dumperId: Long,
        pairBoards: List<PairBoard>,
    ): Quality {
        val nickname =
            userRepository.findById(dumperId).orElse(null)?.nickname
                ?: return Quality(null, null, null, null, 0)

        val history = reportRepository.findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc(nickname)

        if (history.isEmpty()) return Quality(null, null, null, null, 0)

        val pairKeys = pairBoards.map { it.getGameId() to it.getRoundNumber() }.toSet()
        val inPair = history.filter { (it.gameId to it.roundNumber) in pairKeys }
        val baseline = history.filter { (it.gameId to it.roundNumber) !in pairKeys }

        val inPairAcpl = meanAcpl(inPair)
        val baselineAcpl = meanAcpl(baseline)

        if (inPairAcpl == null || baselineAcpl == null) {
            return Quality(null, null, inPairAcpl?.toInt(), baselineAcpl?.toInt(), baseline.size)
        }

        if (baseline.size < properties.pair.minBaselineRounds) {
            return Quality(null, null, inPairAcpl.toInt(), baselineAcpl.toInt(), baseline.size)
        }

        val spread = Statistics.stdev(baseline.mapNotNull { it.acpl?.toDouble() })

        // A floor on the spread, as in `BaselineSignal`: a coincidentally
        // consistent history must not turn an ordinary bad game into a huge z.
        val deviation = maxOf(spread ?: 0.0, MIN_ACPL_SD)

        return Quality(
            throwZ = (inPairAcpl - baselineAcpl) / deviation,
            throwZLocal = null,
            acplInPair = inPairAcpl.toInt(),
            acplBaseline = baselineAcpl.toInt(),
            baselineRounds = baseline.size,
        )
    }

    private fun meanAcpl(reports: List<FairPlayReport>): Double? = Statistics.mean(reports.mapNotNull { it.acpl?.toDouble() })

    /**
     * Net money out of the pair's games, and how one-directional it is.
     *
     * Null — never zero — when the ledger has nothing to say, which is the
     * situation whenever `money.enforce` is off.
     */
    private fun measureFlow(
        dumperId: Long,
        dominantId: Long,
        gameIds: List<String>,
        stakeSum: BigDecimal?,
    ): Pair<BigDecimal?, Double?> {
        if (gameIds.isEmpty()) return null to null

        val flows = pairRepository.findNetFlow(gameIds).associateBy({ it.getUserId() }, { it.getNet() })

        if (flows.isEmpty()) return null to null

        val dumperNet = flows[dumperId] ?: return null to null
        val dominantNet = flows[dominantId] ?: return null to null

        val total = stakeSum ?: return dominantNet to null

        if (total <= BigDecimal.ZERO) return dominantNet to null

        // Only counts when the money moved *away* from the player who threw —
        // the direction is the claim, not the magnitude.
        if (dumperNet >= BigDecimal.ZERO) return dominantNet to null

        val ratio =
            abs(dominantNet.subtract(dumperNet).toDouble()) /
                total.setScale(2, RoundingMode.HALF_UP).toDouble()

        return dominantNet to ratio
    }

    private fun linkWeightOf(
        a: Long,
        b: Long,
    ): Double? {
        val links =
            linkRepository
                .findByUserAIdAndUserBIdAndSourceAndDetailValue(a, b, AccountLinkSource.WITHDRAWAL_TO_ADDRESS, "")
                ?.let { listOf(it) }
                ?: linkRepository.findAllByUserAIdOrUserBId(a, b).filter {
                    (it.userAId == a && it.userBId == b) || (it.userAId == b && it.userBId == a)
                }

        val live = links.filterNot { it.suppressed }

        if (live.isEmpty()) return null

        return 1.0 - live.fold(1.0) { acc, link -> acc * (1.0 - link.weight) }
    }

    private fun record(
        metrics: PairMetrics,
        outcome: PairOutcome,
    ): Boolean {
        val existing =
            findingRepository.findByTypeAndUserAIdAndUserBIdAndModelVersion(
                CollusionFindingType.WIN_TRADING_PAIR,
                metrics.lowId,
                metrics.highId,
                properties.modelVersion,
            )

        if (existing != null && existing.status != CollusionFindingStatus.OPEN) return false

        val finding =
            existing ?: CollusionFinding(
                type = CollusionFindingType.WIN_TRADING_PAIR,
                userAId = metrics.lowId,
                userBId = metrics.highId,
            )

        finding.apply {
            nickname = userRepository.findById(metrics.lowId).orElse(null)?.nickname
            opponentNickname = userRepository.findById(metrics.highId).orElse(null)?.nickname
            userId = metrics.presumedDumperId
            staked = true
            boards = metrics.boards
            distinctGames = metrics.distinctGames
            concentration = metrics.concentrationMin
            challengeShare = metrics.challengeShare
            resultZ = metrics.resultZ
            drawShare = metrics.drawShare
            throwZ = metrics.throwZ
            acplInPair = metrics.acplInPair
            acplBaseline = metrics.acplBaseline
            baselineRounds = metrics.baselineRounds
            netFlowUsd = metrics.netFlowUsd
            netFlowRatio = metrics.netFlowRatio
            linkWeight = metrics.linkWeight
            risk = outcome.risk
            reason = outcome.reason
            modelVersion = properties.modelVersion
        }

        findingRepository.save(finding)

        return true
    }

    private companion object {
        /** Every way a board really ended; a cancellation says nothing about anyone. */
        private val CONCLUDED_STATUSES = GameStatus.FINISHED.map { it.name }

        /** Matches `BaselineSignal.minSd` — the same reason, the same number. */
        private const val MIN_ACPL_SD = 3.0
    }
}
