package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.GameNarrativeDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * The AI recap of a finished round, written by Claude since EG-794 (it was
 * Gemini's). [GeminiClient] is still a bean and no longer called from here.
 */
@Service
class GameNarrativeService(
    private val client: ClaudeClient,
    private val briefer: GameBriefer,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val properties: AnthropicProperties,
) {
    private val log = LoggerFactory.getLogger(GameNarrativeService::class.java)

    /**
     * Return an AI narrative for a finished round (defaults to the current
     * round), generating and caching it on first request. Requires the engine
     * analysis to be `READY`; otherwise the client gets `PENDING` and should
     * retry once the analysis lands. A cached narrative in a different language
     * is regenerated. A refusal is `FAILED` and is not cached.
     */
    @Transactional
    fun getNarrative(
        gameId: String,
        requestedRound: Int? = null,
        lang: String?,
    ): GameNarrativeDto {
        val game =
            gameRepository.findById(gameId).orElse(null)
                ?: return GameNarrativeDto(status = STATUS_FAILED)

        val round = requestedRound ?: game.currentRoundNumber
        val analysis =
            gameAnalysisRepository.findById(GameAnalysisId(gameId, round)).orElse(null)
                ?: return GameNarrativeDto(status = STATUS_PENDING)

        if (analysis.status != GameAnalysisStatus.READY) {
            val status = if (analysis.status == GameAnalysisStatus.FAILED) STATUS_FAILED else STATUS_PENDING

            return GameNarrativeDto(status = status)
        }

        val language = CoachPrompts.languageOf(lang)
        val cached = analysis.narrativeText

        if (!cached.isNullOrBlank() && analysis.narrativeLang == language) {
            return GameNarrativeDto(status = STATUS_READY, text = cached)
        }

        if (!properties.isAvailable) {
            return GameNarrativeDto(status = STATUS_FAILED)
        }

        return try {
            val request =
                ClaudeRequest(
                    purpose = "recap",
                    instructions = CoachPrompts.INSTRUCTIONS,
                    context = briefer.brief(game, gameRoundRepository.findByGameIdAndNumber(gameId, round), analysis),
                    turns = listOf(ClaudeTurn(ClaudeRole.USER, CoachPrompts.recap(language))),
                )

            when (val reply = client.complete(request)) {
                is ClaudeReply.Answer -> {
                    analysis.narrativeText = reply.text
                    analysis.narrativeLang = language
                    gameAnalysisRepository.save(analysis)

                    GameNarrativeDto(status = STATUS_READY, text = reply.text)
                }

                ClaudeReply.Refused -> {
                    log.warn("Claude refused the recap of game {} round {}", gameId, round)

                    GameNarrativeDto(status = STATUS_FAILED)
                }
            }
        } catch (e: Exception) {
            log.warn("Failed to generate narrative for game {} round {}: {}", gameId, round, e.message)

            GameNarrativeDto(status = STATUS_FAILED)
        }
    }

    private companion object {
        private const val STATUS_PENDING = "PENDING"
        private const val STATUS_READY = "READY"
        private const val STATUS_FAILED = "FAILED"
    }
}
