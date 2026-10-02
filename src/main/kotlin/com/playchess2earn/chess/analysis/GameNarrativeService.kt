package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.playchess2earn.chess.analysis.dto.GameNarrativeDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameSide
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional


@Service
class GameNarrativeService(
    private val client: GeminiClient,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val objectMapper: ObjectMapper,
    private val properties: GeminiProperties,
) {
    private val log = LoggerFactory.getLogger(GameNarrativeService::class.java)

    /**
     * Return an AI narrative for a finished round (defaults to the current
     * round), generating and caching it on first request. Requires the engine
     * analysis to be `READY`; otherwise the client gets `PENDING` and should
     * retry once the analysis lands. A cached narrative in a different language
     * is regenerated.
     */
    @Transactional
    fun getNarrative(gameId: String, requestedRound: Int? = null, lang: String?): GameNarrativeDto {
        val game = gameRepository.findById(gameId).orElse(null)
            ?: return GameNarrativeDto(status = STATUS_FAILED)

        val round = requestedRound ?: game.currentRoundNumber
        val analysis = gameAnalysisRepository.findById(GameAnalysisId(gameId, round)).orElse(null)
            ?: return GameNarrativeDto(status = STATUS_PENDING)

        if (analysis.status != GameAnalysisStatus.READY) {
            val status = if (analysis.status == GameAnalysisStatus.FAILED) STATUS_FAILED else STATUS_PENDING
            return GameNarrativeDto(status = status)
        }

        // An anonymous query string, bound for the prompt, the cache key and a
        // varchar(255): anything but a language tag reads as English (EG-500).
        val language = lang?.takeIf { LANGUAGE_TAG.matches(it) } ?: DEFAULT_LANG
        val cached = analysis.narrativeText

        if (!cached.isNullOrBlank() && analysis.narrativeLang == language) {
            return GameNarrativeDto(status = STATUS_READY, text = cached)
        }

        if (!properties.enabled || properties.apiKey.isNullOrBlank()) {
            return GameNarrativeDto(status = STATUS_FAILED)
        }

        return try {
            val moves = analysis.movesJson
                ?.let { objectMapper.readValue<List<GameMoveAnalysis>>(it) }
                ?: emptyList()

            // The round's own players and result: every rematch swaps the
            // colours (EG-501), and the game's row is about the round being
            // played now. A row from before the seats were kept reads the game's.
            val played = gameRoundRepository.findByGameIdAndNumber(gameId, round)

            val prompt = buildPrompt(
                whiteNickname = played?.whitePlayerNickname ?: game.whitePlayerNickname,
                blackNickname = played?.blackPlayerNickname ?: game.blackPlayerNickname,
                winnerSide = if (played != null) played.winnerSide else game.winnerSide,
                analysis = analysis,
                moves = moves,
                language = language,
            )

            val text = client.generate(prompt).trim()

            analysis.narrativeText = text
            analysis.narrativeLang = language
            gameAnalysisRepository.save(analysis)

            GameNarrativeDto(status = STATUS_READY, text = text)
        } catch (e: Exception) {
            log.warn("Failed to generate narrative for game {} round {}: {}", gameId, round, e.message)
            GameNarrativeDto(status = STATUS_FAILED)
        }
    }

    private fun buildPrompt(
        whiteNickname: String?,
        blackNickname: String?,
        winnerSide: GameSide?,
        analysis: GameAnalysis,
        moves: List<GameMoveAnalysis>,
        language: String,
    ): String {
        val white = whiteNickname ?: "White"
        val black = blackNickname ?: "Black"
        val result = when (winnerSide) {
            GameSide.WHITE -> "$white (White) won."
            GameSide.BLACK -> "$black (Black) won."
            null -> "The game was a draw."
        }

        val moveLines = moves.joinToString("\n") { move ->
            val mover = if (move.side == "black") black else white
            val eval = when {
                move.mate != null -> "mate in ${move.mate}"
                move.cp != null -> "${move.cp} cp"
                else -> "?"
            }
            val judgment = move.judgment?.let { " [$it]" } ?: ""
            "${move.ply}. ${move.san ?: move.uci ?: "?"} ($mover) — eval $eval$judgment"
        }

        return """
            You are a chess commentator. Write an engaging, easy-to-read recap of the
            following game for the players to read after the game. Cover the opening,
            the key turning points (blunders, mistakes, missed chances), and how the
            result came about. Keep it to 2-4 short paragraphs, friendly and concrete.
            Do not use Markdown headers or bullet lists — plain prose only.

            Write the recap in this language (ISO code): $language

            Players: White = $white, Black = $black.
            Result: $result
            Accuracy: White ${fmt(analysis.whiteAccuracy)}%, Black ${fmt(analysis.blackAccuracy)}%.
            White had ${analysis.whiteInaccuracies ?: 0} inaccuracies, ${analysis.whiteMistakes ?: 0} mistakes, ${analysis.whiteBlunders ?: 0} blunders.
            Black had ${analysis.blackInaccuracies ?: 0} inaccuracies, ${analysis.blackMistakes ?: 0} mistakes, ${analysis.blackBlunders ?: 0} blunders.

            Moves (ply. SAN (mover) — engine eval from White's perspective, judgment if notable):
            $moveLines
        """.trimIndent()
    }

    private fun fmt(value: Double?): String =
        value?.let { "%.1f".format(it) } ?: "?"

    private companion object {
        private const val STATUS_PENDING = "PENDING"
        private const val STATUS_READY = "READY"
        private const val STATUS_FAILED = "FAILED"
        private const val DEFAULT_LANG = "en"

        /** `en`, `pt-BR`, `zh-Hant`: a language and an optional region or script. */
        private val LANGUAGE_TAG = Regex("[a-z]{2,3}(-[A-Za-z0-9]{2,8})?")
    }
}
