package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.CoachQuestionDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset

/** Where a coach answer goes as it is written: the SSE stream, in the app. */
interface CoachSink {
    fun delta(text: String)

    fun done(remainingFreeQuestions: Int)

    fun error(
        code: String,
        message: String,
        remainingFreeQuestions: Int,
    )
}

/** The sink's client went away mid-answer; nothing more can reach it. */
class CoachClientGoneException(
    cause: Throwable,
) : RuntimeException(cause)

/**
 * A question that passed every check and has been counted against the day:
 * what [GameCoachService.answer] needs, with no entity and no transaction.
 */
data class CoachSession(
    val userId: Long,
    val day: LocalDate,
    val gameId: String,
    val round: Int,
    val request: ClaudeRequest,
    val remainingFreeQuestions: Int,
)

/**
 * The post-game coach (EG-794): a player's question about one finished round,
 * answered by Claude from the round's engine analysis.
 *
 * Two steps, so that every refusal is an ordinary JSON error and nothing is
 * held open while the model writes: [open] checks and counts the question in
 * one short transaction, then [answer] streams the reply with no transaction
 * at all.
 */
@Service
class GameCoachService(
    private val client: ClaudeClient,
    private val briefer: GameBriefer,
    private val gameRepository: GameRepository,
    private val gameRoundRepository: GameRoundRepository,
    private val gameAnalysisRepository: GameAnalysisRepository,
    private val usageRepository: CoachQuestionUsageRepository,
    private val anthropic: AnthropicProperties,
    private val coach: CoachProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(GameCoachService::class.java)

    /**
     * The refusals, cheapest and least the player's fault first, the quota
     * last — a question that would be refused anyway costs nothing:
     * 404 for no such game or round, 400 for a ply the round does not have
     * (EG-806), 409 [ApiErrorCode.COACH_GAME_NOT_FINISHED]
     * while the game is being played (any round of it: the coach sees the
     * engine's best moves), 409 [ApiErrorCode.COACH_ANALYSIS_NOT_READY], 503
     * [ApiErrorCode.COACH_UNAVAILABLE], 402 [ApiErrorCode.COACH_QUOTA_EXCEEDED].
     */
    @Transactional
    fun open(
        gameId: String,
        userId: Long,
        body: CoachQuestionDto,
    ): CoachSession {
        val game =
            gameRepository.findById(gameId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Game not found")

        val round = body.round ?: game.currentRoundNumber

        if (round < 1 || round > game.currentRoundNumber) {
            throw ApiException(HttpStatus.NOT_FOUND, "Round not found")
        }

        if (game.status.isInProgress) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.COACH_GAME_NOT_FINISHED,
                "The coach opens once the game is over",
            )
        }

        val analysis = gameAnalysisRepository.findById(GameAnalysisId(gameId, round)).orElse(null)

        if (analysis == null || analysis.status != GameAnalysisStatus.READY) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.COACH_ANALYSIS_NOT_READY,
                "The engine analysis of this round is not ready yet",
            )
        }

        val played = gameRoundRepository.findByGameIdAndNumber(gameId, round)
        val focus =
            body.ply?.let { ply ->
                briefer.focus(game, played, analysis, ply)
                    ?: throw ApiException(HttpStatus.BAD_REQUEST, "The round has no move $ply")
            }

        if (!anthropic.isAvailable) {
            throw unavailable()
        }

        val day = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)
        val limit = coach.freeQuestionsPerDay

        if (limit < 1 || usageRepository.reserve(userId, day, limit) == 0) {
            throw CodedApiException(
                HttpStatus.PAYMENT_REQUIRED,
                ApiErrorCode.COACH_QUOTA_EXCEEDED,
                "You have used today's free coach questions",
            )
        }

        val language = CoachPrompts.languageOf(body.lang)
        val request =
            ClaudeRequest(
                purpose = "coach",
                instructions = CoachPrompts.INSTRUCTIONS,
                context = briefer.brief(game, played, analysis),
                turns = turns(body, language, focus),
            )

        return CoachSession(
            userId = userId,
            day = day,
            gameId = gameId,
            round = round,
            request = request,
            remainingFreeQuestions = remaining(userId, day),
        )
    }

    /**
     * Streams the answer into [sink] and closes it with `done`, or with
     * `error` and the question given back when the model refused or the call
     * failed. A client that went away keeps the question counted: the answer
     * was being paid for.
     */
    fun answer(
        session: CoachSession,
        sink: CoachSink,
    ) {
        try {
            when (client.stream(session.request) { sink.delta(it) }) {
                is ClaudeReply.Answer -> {
                    sink.done(session.remainingFreeQuestions)
                }

                ClaudeReply.Refused -> {
                    log.warn("Claude refused a coach question on game {} round {}", session.gameId, session.round)

                    sink.error(REFUSED, "The coach cannot answer that question", refund(session))
                }
            }
        } catch (e: CoachClientGoneException) {
            log.info("Coach client on game {} left mid-answer: {}", session.gameId, e.cause?.message)
        } catch (e: Exception) {
            log.warn("Coach answer on game {} round {} failed: {}", session.gameId, session.round, e.message)

            try {
                sink.error(FAILED, "The coach could not answer, try again", refund(session))
            } catch (_: CoachClientGoneException) {
                // Nobody left to tell.
            }
        }
    }

    /** Gives the question back; the free questions left after it. */
    fun refund(session: CoachSession): Int {
        usageRepository.release(session.userId, session.day)

        return remaining(session.userId, session.day)
    }

    fun unavailable(): CodedApiException =
        CodedApiException(HttpStatus.SERVICE_UNAVAILABLE, ApiErrorCode.COACH_UNAVAILABLE, "The coach is not available right now")

    private fun remaining(
        userId: Long,
        day: LocalDate,
    ): Int = (coach.freeQuestionsPerDay - usageRepository.questionsOn(userId, day)).coerceAtLeast(0)

    /**
     * The client's history, then the question. A conversation opens with the
     * player, so assistant turns before the first question are dropped.
     */
    private fun turns(
        body: CoachQuestionDto,
        language: String,
        focus: String?,
    ): List<ClaudeTurn> {
        val history =
            body.history
                .map { turn ->
                    ClaudeTurn(
                        role = if (turn.role == "assistant") ClaudeRole.ASSISTANT else ClaudeRole.USER,
                        text = turn.text.orEmpty(),
                    )
                }.dropWhile { it.role == ClaudeRole.ASSISTANT }

        return history + ClaudeTurn(ClaudeRole.USER, CoachPrompts.question(language, body.question.orEmpty(), focus))
    }

    companion object {
        /** SSE `error` code: the model declined to answer. */
        const val REFUSED = "COACH_REFUSED"

        /** SSE `error` code: the call failed. */
        const val FAILED = "COACH_FAILED"
    }
}
