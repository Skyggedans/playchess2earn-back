package com.playchess2earn.chess.fairplay

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.fairplay.dto.FairPlayDossierDto
import com.playchess2earn.chess.fairplay.dto.FairPlayGameDto
import com.playchess2earn.chess.fairplay.dto.FairPlayPlyDto
import com.playchess2earn.chess.fairplay.dto.FairPlayPuzzleDto
import com.playchess2earn.chess.fairplay.dto.FairPlaySignalDto
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Assembles the detector's working for a review panel.
 *
 * Every score is shown next to the measurements and the sample size it came
 * from, and a signal that could not be computed says so rather than appearing as
 * a zero. A panel asked to end somebody's account has to be able to disagree
 * with the detector, and it cannot disagree with a number it cannot see behind.
 */
@Service
class FairPlayQueryService(
    private val reportRepository: FairPlayReportRepository,
    private val riskService: FairPlayRiskService,
    private val objectMapper: ObjectMapper,
    private val properties: FairPlayProperties,
) {
    private val log = LoggerFactory.getLogger(FairPlayQueryService::class.java)

    /** Null when the player has no reports at all — an empty dossier is not a clean one. */
    @Transactional(readOnly = true)
    fun dossier(nickname: String): FairPlayDossierDto? {
        val reports = reportRepository.findTop24ByNicknameAndStakedTrueOrderByCreatedAtDesc(nickname)
        // Read beside the games, never averaged with them (EG-818).
        val puzzles = reportRepository.findTop24ByNicknameAndSourceOrderByCreatedAtDesc(nickname, FairPlayReportSource.PUZZLE)

        if (reports.isEmpty() && puzzles.isEmpty()) return null

        // `review`, not `assess`: this is a human reading stored evidence, and
        // the action gate must not hollow out a dossier a panel is voting on.
        val assessment = riskService.review(nickname)

        return FairPlayDossierDto(
            nickname = nickname,
            modelVersion = properties.modelVersion,
            aggregateRisk = assessment?.aggregateRisk,
            gamesConsidered = assessment?.gamesConsidered ?: 0,
            gamesOverFloor = assessment?.gamesOverFloor ?: 0,
            games = reports.take(properties.autodetect.windowGames).map(::toGameDto),
            puzzles = puzzles.map(::toPuzzleDto),
        )
    }

    private fun toPuzzleDto(report: FairPlayReport): FairPlayPuzzleDto =
        FairPlayPuzzleDto(
            sessionId = report.gameId.removePrefix("puzzle:"),
            seat = report.roundNumber,
            playedAt = report.createdAt?.time,
            stake = report.stake,
            risk = report.risk,
            reasons = report.reason?.split(',')?.filter { it.isNotBlank() }.orEmpty(),
            heldUntil = report.heldUntil?.time,
            clearedAt = report.clearedAt?.time,
            detailsJson = report.detailsJson,
        )

    private fun toGameDto(report: FairPlayReport): FairPlayGameDto {
        val fusion = properties.fusion

        return FairPlayGameDto(
            gameId = report.gameId,
            roundNumber = report.roundNumber,
            side = report.side,
            playedAt = report.createdAt?.time,
            variant = report.variant,
            speed = report.speed,
            stake = report.stake,
            recorded = report.recorded,
            rating = report.rating,
            opponentRating = report.opponentRating,
            risk = report.risk,
            contextWeight = report.contextWeight,
            insufficient = report.insufficient,
            reason = report.reason,
            engine = report.engine,
            engineVersion = report.engineVersion,
            moveTimeMs = report.moveTimeMs,
            totalPlies = report.totalPlies,
            scoredPlies = report.scoredPlies,
            criticalPlies = report.criticalPlies,
            signals =
                listOf(
                    FairPlaySignalDto(
                        name = "timing",
                        score = report.sTiming,
                        weight = fusion.weightTiming,
                        plainLanguage = timingWording(report),
                        sampleSize = report.scoredPlies,
                        measurements =
                            mapOf(
                                "thinkTimeVsDifficulty" to report.thinkTimeRho,
                                "paceVariation" to report.thinkTimeLogCv,
                                "longThinksOnObviousMoves" to report.inversionRate,
                            ),
                    ),
                    FairPlaySignalDto(
                        name = "match",
                        score = report.sMatch,
                        weight = fusion.weightMatch,
                        plainLanguage = matchWording(report),
                        sampleSize = report.criticalPlies,
                        measurements =
                            mapOf(
                                "matchOnHardPositions" to report.criticalMatchRate,
                                "matchOverall" to report.overallMatchRate,
                                "expectedForRating" to report.expectedMatchRate,
                                "standardDeviations" to report.matchZ,
                            ),
                    ),
                    FairPlaySignalDto(
                        name = "consistency",
                        score = report.sConsistency,
                        weight = fusion.weightConsistency,
                        plainLanguage = consistencyWording(report),
                        sampleSize = report.scoredPlies,
                        measurements =
                            mapOf(
                                "variationBetweenPhases" to report.phaseAcplCv,
                                "declineUnderTimePressure" to report.clockDegradation,
                                "averageLoss" to report.acpl?.toDouble(),
                                "engineAccuracy" to report.engineAccuracy,
                            ),
                    ),
                    FairPlaySignalDto(
                        name = "baseline",
                        score = report.sBaseline,
                        weight = fusion.weightBaseline,
                        plainLanguage = baselineWording(report),
                        sampleSize = report.baselineGames,
                        measurements =
                            mapOf(
                                "vsOwnHistory" to report.selfZ,
                                "vsRating" to report.ratingZ,
                            ),
                    ),
                ),
            plies = parsePlies(report),
        )
    }

    private fun timingWording(report: FairPlayReport): String =
        when {
            report.sTiming == null -> "Not measurable — too few timed moves, or a speed where the clock sets the pace."
            report.sTiming!! >= 0.7 -> "Pace barely follows the position, and the longest thinks fall on easy moves."
            report.sTiming!! >= 0.4 -> "Pace follows the position more loosely than usual."
            else -> "Thinks where the position is hard, as a human does."
        }

    private fun matchWording(report: FairPlayReport): String =
        when {
            report.sMatch == null -> "Not measurable — this game had too few genuinely hard positions."
            report.sMatch!! >= 0.7 -> "Agrees with the engine's first choice on hard positions far above this rating."
            report.sMatch!! >= 0.4 -> "Agrees on hard positions somewhat above this rating."
            else -> "Agrees about as often as this rating predicts."
        }

    private fun consistencyWording(report: FairPlayReport): String =
        when {
            report.sConsistency == null -> "Not measurable — too short, or the game never reached time trouble."
            report.sConsistency!! >= 0.7 -> "Unusually even across the game, and no decline once the clock got short."
            else -> "Varies across the game the way a human's play does."
        }

    private fun baselineWording(report: FairPlayReport): String =
        when {
            report.sBaseline == null -> {
                "Not measurable — no comparable history on this ladder yet."
            }

            report.baselineGames < properties.baseline.minGames -> {
                "Judged against rating alone; this account has too little history to compare against itself."
            }

            report.sBaseline!! >= 0.7 -> {
                "A sharp break from how this account has played until now."
            }

            else -> {
                "In line with how this account usually plays."
            }
        }

    private fun parsePlies(report: FairPlayReport): List<FairPlayPlyDto> =
        try {
            report.detailsJson
                ?.let { objectMapper.readValue<List<Map<String, Any?>>>(it) }
                ?.map { row ->
                    FairPlayPlyDto(
                        ply = (row["ply"] as? Number)?.toInt() ?: 0,
                        difficulty = (row["d"] as? Number)?.toDouble(),
                        thinkMs = (row["thinkMs"] as? Number)?.toLong(),
                        matched = row["matched"] as? Boolean,
                        cpLoss = (row["cpLoss"] as? Number)?.toInt(),
                        usable = row["usable"] as? Boolean,
                    )
                }.orEmpty()
        } catch (e: Exception) {
            log.warn("Cannot read fair-play detail for {} round {}: {}", report.gameId, report.roundNumber, e.message)

            emptyList()
        }
}
