package com.playchess2earn.chess.fairplay

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.analysis.GameAnalysis
import com.playchess2earn.chess.analysis.GameAnalysisId
import com.playchess2earn.chess.analysis.GameAnalysisRepository
import com.playchess2earn.chess.analysis.GameAnalysisStatus
import com.playchess2earn.chess.analysis.GameMoveAnalysis
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.RoundSeats
import com.playchess2earn.chess.game.seats
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal

/**
 * Scores one round for both players and writes their reports.
 *
 * Nothing here decides anything about an account. It measures, records what it
 * measured, and stops — the aggregation across games and the decision to involve
 * humans live elsewhere, and the punishment lives with the humans.
 */
@Service
class FairPlayScoringService(
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val reportRepository: FairPlayReportRepository,
    private val userRatingRepository: UserRatingRepository,
    private val extractor: PlyFeatureExtractor,
    private val difficultyModel: DifficultyModel,
    private val timingSignal: TimingSignal,
    private val matchRateSignal: MatchRateSignal,
    private val consistencySignal: ConsistencySignal,
    private val baselineSignal: BaselineSignal,
    private val contextWeight: ContextWeight,
    private val objectMapper: ObjectMapper,
    private val properties: FairPlayProperties,
    private val antiCheat: AntiCheatProperties,
) {
    private val log = LoggerFactory.getLogger(FairPlayScoringService::class.java)

    /**
     * Recomputes and upserts both sides' reports for a round.
     *
     * Idempotent: the round is re-scored from scratch every time, so a replay
     * after a model change simply overwrites with the newer reading.
     */
    @IgnorableReturnValue
    @Transactional
    fun score(
        gameId: String,
        roundNumber: Int,
    ): List<FairPlayReport> {
        // The master switch is checked here rather than only in the sweep,
        // because FairPlayListener is durable: an analysis-ready event queued
        // while the system was on is replayed after a restart, and would
        // otherwise score a round the operator has since switched everything off
        // for.
        if (!antiCheat.enabled || !properties.enabled) return emptyList()

        val game = gameRepository.findById(gameId).orElse(null) ?: return emptyList()
        val analysis = gameAnalysisRepository.findById(GameAnalysisId(gameId, roundNumber)).orElse(null)

        if (analysis == null || analysis.status != GameAnalysisStatus.READY) return emptyList()
        if (game.lobby.variant !in properties.variants) return emptyList()

        val staked = game.lobby.bet > BigDecimal.ZERO

        if (properties.stakedOnly && !staked) return emptyList()

        val moves = game.allMoves.filter { it.roundNumber == roundNumber }.sortedBy { it.number }
        val analyses = parseMoves(analysis) ?: return emptyList()

        val features =
            extractor.extract(
                variant = game.lobby.variant,
                timeLimit = game.lobby.timeLimit,
                moves = moves,
                analyses = analyses,
            ) ?: return emptyList()

        val context = PlyContext(evalSeries = analyses.sortedBy { it.ply }.map { it.cp })
        val difficulties = features.associate { it.ply to difficultyModel.difficulty(it, context) }

        // The round's own players. Scoring runs once the analysis is ready, by
        // when the next round — seated the other way round, since every rematch
        // swaps the colours (EG-501) — may be under way.
        val seats = gameRoundRepository.findByGameIdAndNumber(gameId, roundNumber)?.seats ?: game.seats

        return GameSide.entries
            .map { side -> scoreSide(game, roundNumber, seats, side, analysis, features, difficulties, staked) }
            .map(reportRepository::save)
    }

    private fun scoreSide(
        game: Game,
        roundNumber: Int,
        seats: RoundSeats,
        side: GameSide,
        analysis: GameAnalysis,
        features: List<PlyFeatures>,
        difficulties: Map<Int, Double>,
        staked: Boolean,
    ): FairPlayReport {
        val own = features.filter { it.side == side }
        val nickname = seats.nicknameOf(side) ?: "?"
        val userId = seats.playerIdOf(side)

        val speed =
            SpeedClassifier.classify(
                game.lobby.timeLimit,
                game.lobby.time,
                game.lobby.timeIncrement,
            )

        val rating = ratingOf(userId, game, side)
        val opponentRating = ratingOf(seats.playerIdOf(side.negate()), game, side.negate())

        val timing = timingSignal.evaluate(own, difficulties, speed)
        val match = matchRateSignal.evaluate(own, difficulties, rating)
        val consistency =
            consistencySignal.evaluate(
                own,
                game.lobby.time.takeIf { game.lobby.timeLimit == com.playchess2earn.chess.shared.chess.GameTimeLimit.LIMITED },
            )

        val history = baselineHistory(nickname, game, speed, analysis)
        val baseline =
            baselineSignal.evaluate(
                criticalMatchRate = match.criticalMatchRate,
                acpl = consistency.acpl,
                rating = rating,
                history = history,
            )

        val weight =
            contextWeight.weigh(
                stake = game.lobby.bet.takeIf { staked },
                rating = rating,
                opponentRating = opponentRating,
                isRecorded = game.lobby.recordable,
            )

        val scoredPlies = own.count { it.isUsable }
        val fused = fuse(timing.score, match.score, consistency.score, baseline.score, scoredPlies)

        return buildReport(
            game = game,
            roundNumber = roundNumber,
            side = side,
            nickname = nickname,
            userId = userId,
            speed = speed,
            staked = staked,
            analysis = analysis,
            own = own,
            difficulties = difficulties,
            timing = timing,
            match = match,
            consistency = consistency,
            baseline = baseline,
            rating = rating,
            opponentRating = opponentRating,
            weight = weight,
            fused = fused,
            scoredPlies = scoredPlies,
        )
    }

    /**
     * Combines the signals that could be computed, re-weighting around the ones
     * that could not.
     *
     * A missing signal is never treated as a zero. Zero is a claim of innocence,
     * and averaging one in for "the game was too short to tell" would quietly
     * exonerate exactly the games that carry the least information.
     */
    private fun fuse(
        timing: Double?,
        match: Double?,
        consistency: Double?,
        baseline: Double?,
        scoredPlies: Int,
    ): FusedScore {
        val config = properties.fusion

        val terms =
            listOfNotNull(
                timing?.let { config.weightTiming to it },
                match?.let { config.weightMatch to it },
                consistency?.let { config.weightConsistency to it },
                baseline?.let { config.weightBaseline to it },
            )

        if (terms.size < properties.minSignals) {
            return FusedScore(null, "only ${terms.size} of 4 signals could be computed")
        }

        if (scoredPlies < properties.minScoredPlies) {
            return FusedScore(null, "only $scoredPlies scorable plies")
        }

        val total = terms.sumOf { it.first }

        if (total <= 0.0) return FusedScore(null, "no signal carries any weight")

        return FusedScore(Statistics.clamp(terms.sumOf { it.first * it.second } / total, 0.0, 1.0), null)
    }

    private data class FusedScore(
        val value: Double?,
        val reason: String?,
    )

    /**
     * The player's earlier games on the same ladder, restricted to reports that
     * are actually comparable with this one.
     */
    private fun baselineHistory(
        nickname: String,
        game: Game,
        speed: com.playchess2earn.chess.shared.chess.Speed,
        analysis: GameAnalysis,
    ): List<BaselineSample> =
        reportRepository
            .findTop24ByNicknameAndVariantAndSpeedAndStakedTrueOrderByCreatedAtDesc(
                nickname,
                game.lobby.variant,
                speed,
            ).asSequence()
            .filter { it.gameId != game.id }
            .filter { it.modelVersion == properties.modelVersion }
            .filter { it.engineVersion == analysis.engineVersion && it.moveTimeMs == analysis.moveTimeMs }
            .filter { !it.insufficient }
            .take(properties.baseline.windowGames)
            .map { BaselineSample(criticalMatchRate = it.criticalMatchRate, acpl = it.acpl) }
            .toList()

    private fun buildReport(
        game: Game,
        roundNumber: Int,
        side: GameSide,
        nickname: String,
        userId: Long?,
        speed: com.playchess2earn.chess.shared.chess.Speed,
        staked: Boolean,
        analysis: GameAnalysis,
        own: List<PlyFeatures>,
        difficulties: Map<Int, Double>,
        timing: TimingOutcome,
        match: MatchOutcome,
        consistency: ConsistencyOutcome,
        baseline: BaselineOutcome,
        rating: Int?,
        opponentRating: Int?,
        weight: Double,
        fused: FusedScore,
        scoredPlies: Int,
    ): FairPlayReport {
        val existing =
            reportRepository
                .findById(FairPlayReportId(game.id, roundNumber, side))
                .orElse(null)

        val report =
            existing ?: FairPlayReport(
                gameId = game.id,
                roundNumber = roundNumber,
                side = side,
                nickname = nickname,
                variant = game.lobby.variant,
                speed = speed,
            )

        return report.apply {
            this.nickname = nickname
            this.userId = userId
            this.variant = game.lobby.variant
            this.speed = speed
            this.staked = staked
            this.stake = game.lobby.bet.takeIf { staked }
            this.recorded = game.lobby.recordable
            this.engine = analysis.engine
            this.engineVersion = analysis.engineVersion
            this.moveTimeMs = analysis.moveTimeMs
            this.modelVersion = properties.modelVersion
            this.totalPlies = own.size
            this.scoredPlies = scoredPlies
            this.criticalPlies = match.criticalPlies
            this.thinkTimeRho = timing.rho
            this.thinkTimeLogCv = timing.logCv
            this.inversionRate = timing.inversionRate
            this.criticalMatchRate = match.criticalMatchRate
            this.overallMatchRate = match.overallMatchRate
            this.expectedMatchRate = match.expectedMatchRate
            this.matchZ = match.z
            this.acpl = consistency.acpl
            this.engineAccuracy = accuracyOf(analysis, side)
            this.phaseAcplCv = consistency.phaseAcplCv
            this.clockDegradation = consistency.clockDegradation
            this.baselineGames = baseline.baselineGames
            this.selfZ = baseline.selfZ
            this.ratingZ = baseline.ratingZ
            this.rating = rating
            this.opponentRating = opponentRating
            this.sTiming = timing.score
            this.sMatch = match.score
            this.sConsistency = consistency.score
            this.sBaseline = baseline.score
            this.contextWeight = weight
            this.risk = fused.value?.let { Statistics.clamp(it * weight, 0.0, 1.0) }
            this.insufficient = fused.value == null
            this.reason = fused.reason
            this.detailsJson = detailsOf(own, difficulties)
        }
    }

    /** Per-ply detail a moderator can chart, capped so one row stays a row. */
    private fun detailsOf(
        own: List<PlyFeatures>,
        difficulties: Map<Int, Double>,
    ): String? =
        try {
            objectMapper.writeValueAsString(
                own.take(properties.detailsMaxPlies).map { ply ->
                    mapOf(
                        "ply" to ply.ply,
                        "d" to difficulties[ply.ply],
                        "thinkMs" to ply.thinkMs,
                        "matched" to (ply.bestUci != null && ply.uci.equals(ply.bestUci, ignoreCase = true)),
                        "cpLoss" to ply.cpLoss,
                        "usable" to ply.isUsable,
                    )
                },
            )
        } catch (e: Exception) {
            log.warn("Cannot serialise fair-play detail: {}", e.message)

            null
        }

    private fun parseMoves(analysis: GameAnalysis): List<GameMoveAnalysis>? =
        try {
            analysis.movesJson?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) }
        } catch (e: Exception) {
            log.warn("Cannot read analysis moves for {} round {}: {}", analysis.gameId, analysis.roundNumber, e.message)

            null
        }

    private fun accuracyOf(
        analysis: GameAnalysis,
        side: GameSide,
    ): Double? =
        when (side) {
            GameSide.WHITE -> analysis.whiteAccuracy
            GameSide.BLACK -> analysis.blackAccuracy
        }

    /**
     * Current rating on the ladder this game belongs to.
     *
     * Deliberately the current value rather than a pre-game reconstruction: it is
     * one row instead of a join per player per game, and one game's delta cannot
     * move it far enough to change which side of a threshold anyone lands on.
     */
    private fun ratingOf(
        userId: Long?,
        game: Game,
        side: GameSide,
    ): Int? {
        if (userId == null) return null

        val speed =
            SpeedClassifier.classify(
                game.lobby.timeLimit,
                game.lobby.time,
                game.lobby.timeIncrement,
            )

        return userRatingRepository
            .findByUserIdAndVariantAndSpeed(userId, game.lobby.variant, speed)
            ?.rating
            ?.toInt()
    }
}
