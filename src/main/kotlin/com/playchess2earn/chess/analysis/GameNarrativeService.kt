package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.GameNarrativeDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The AI recap of a finished round, written by Claude since EG-794 (it was
 * Gemini's). [GeminiClient] is still a bean and no longer called from here.
 *
 * Kept per round and site language in `game_narratives` (EG-803): the
 * endpoint is public and every recap is an Opus call, so each (round,
 * language) is paid for once. A request that finds no recap claims the key in
 * the database before it calls the model, and every request that finds the
 * claim taken reads `PENDING` and polls, as it does while the engine analysis
 * runs — so two requests at once, on one replica or two, make one call.
 *
 * Paid since EG-807: a recap is served only to a signed-in viewer who has
 * unlocked the round — players and spectators alike — and anyone else reads
 * `LOCKED`, which neither writes a recap nor costs anything.
 */
@Service
class GameNarrativeService(
    private val client: ClaudeClient,
    private val briefer: GameBriefer,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val narrativeRepository: GameNarrativeRepository,
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val properties: AnthropicProperties,
    private val credits: AnalysisCreditService,
) {
    private val log = LoggerFactory.getLogger(GameNarrativeService::class.java)

    /**
     * How long a claim holds: every attempt the SDK makes at its timeout, and
     * a margin. One older than that belongs to a request that died or hung,
     * and the next request takes it over.
     */
    private val claimTtlSeconds: Long =
        properties.requestTimeoutMs * (AnthropicConfig.MAX_RETRIES + 1) / MILLIS_PER_SECOND + CLAIM_MARGIN_SECONDS

    /**
     * Return an AI narrative for a finished round (defaults to the current
     * round) in the site language [lang] belongs to, writing and keeping it on
     * first request. Requires the engine analysis to be `READY`; otherwise the
     * client gets `PENDING` and should retry once the analysis lands. While
     * another request is writing the same recap it is `PENDING` too. A refusal
     * is `FAILED` and is not kept.
     *
     * Once the analysis is READY, an earlier round of a series still being
     * played reads `LOCKED` with `GAME_NOT_FINISHED` for everybody, then a
     * guest ([viewerId] null) reads `LOCKED`
     * with the reason `SIGN_IN`, and a viewer who has not unlocked the round
     * `LOCKED` with `UNLOCK` — before any recap is read or written.
     *
     * No transaction: the claim has to be committed, and seen by the other
     * replica, before the model is called, and nothing is held open while it
     * writes. Every repository statement commits on its own.
     */
    fun getNarrative(
        gameId: String,
        requestedRound: Int? = null,
        lang: String?,
        viewerId: Long?,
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

        // A round of a series still being played stays shut to everybody,
        // unlocked or not: the recap reads the engine's best moves.
        if (game.status.isInProgress) {
            return GameNarrativeDto(status = STATUS_LOCKED, reason = REASON_GAME_NOT_FINISHED)
        }

        if (viewerId == null) {
            return GameNarrativeDto(status = STATUS_LOCKED, reason = REASON_SIGN_IN)
        }

        if (!credits.isUnlocked(viewerId, gameId, round)) {
            return GameNarrativeDto(status = STATUS_LOCKED, reason = REASON_UNLOCK)
        }

        val language = CoachPrompts.languageOf(lang)
        val kept = narrativeRepository.findReadyText(gameId, round, language)

        if (kept != null) {
            return GameNarrativeDto(status = STATUS_READY, text = kept)
        }

        if (!properties.isAvailable) {
            return GameNarrativeDto(status = STATUS_FAILED)
        }

        val token = UUID.randomUUID().toString()

        if (narrativeRepository.claim(gameId, round, language, token, claimTtlSeconds) == 0) {
            // Another request is writing it, or has just written it.
            val written = narrativeRepository.findReadyText(gameId, round, language)

            return if (written != null) {
                GameNarrativeDto(status = STATUS_READY, text = written)
            } else {
                GameNarrativeDto(status = STATUS_PENDING)
            }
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
                    if (narrativeRepository.store(gameId, round, language, token, reply.text) == 0) {
                        log.warn("The recap of game {} round {} in {} outlived its claim and was not kept", gameId, round, language)
                    }

                    GameNarrativeDto(status = STATUS_READY, text = reply.text)
                }

                ClaudeReply.Refused -> {
                    log.warn("Claude refused the recap of game {} round {}", gameId, round)
                    release(gameId, round, language, token)

                    GameNarrativeDto(status = STATUS_FAILED)
                }
            }
        } catch (e: Exception) {
            log.warn("Failed to generate narrative for game {} round {}: {}", gameId, round, e.message)
            release(gameId, round, language, token)

            GameNarrativeDto(status = STATUS_FAILED)
        }
    }

    /** Gives the claim up after a failure, which may be the database's own. */
    private fun release(
        gameId: String,
        round: Int,
        language: String,
        token: String,
    ) {
        try {
            narrativeRepository.release(gameId, round, language, token)
        } catch (e: Exception) {
            log.warn("Could not give up the recap claim on game {} round {}: {}", gameId, round, e.message)
        }
    }

    private companion object {
        private const val STATUS_PENDING = "PENDING"
        private const val STATUS_READY = "READY"
        private const val STATUS_FAILED = "FAILED"
        private const val STATUS_LOCKED = "LOCKED"
        private const val REASON_SIGN_IN = "SIGN_IN"
        private const val REASON_UNLOCK = "UNLOCK"
        private const val REASON_GAME_NOT_FINISHED = "GAME_NOT_FINISHED"
        private const val MILLIS_PER_SECOND = 1_000L
        private const val CLAIM_MARGIN_SECONDS = 60L
    }
}
