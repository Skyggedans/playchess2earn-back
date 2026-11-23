package com.playchess2earn.chess.analysis.dto

import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size

/**
 * One earlier turn of the conversation with the coach, as the client keeps it
 * (EG-794). The server keeps no conversation: the client sends it back with
 * every question.
 */
data class CoachTurnDto(
    @param:JsonProperty("role")
    @field:NotNull(message = "required")
    @field:Pattern(regexp = "user|assistant", message = "role")
    val role: String?,
    @param:JsonProperty("text")
    @field:NotBlank(message = "required")
    @field:Size(max = CoachQuestionDto.MAX_TURN_LENGTH, message = "length")
    val text: String?,
)

/** `POST /game/{gameId}/coach` (EG-794). */
data class CoachQuestionDto(
    /** The round asked about; the game's current one when absent. */
    @param:JsonProperty("round")
    val round: Int? = null,
    /**
     * The move asked about (EG-806), 1-based over the round's plies, or null
     * for a question about the whole game.
     */
    @param:JsonProperty("ply")
    val ply: Int? = null,
    /** The answer's site language (`SiteLanguages`); any other tag reads as English. */
    @param:JsonProperty("lang")
    val lang: String? = null,
    @param:JsonProperty("question")
    @field:NotBlank(message = "required")
    @field:Size(max = MAX_QUESTION_LENGTH, message = "length")
    val question: String?,
    /** The conversation so far, oldest first. */
    @param:JsonProperty("history")
    @field:Size(max = MAX_HISTORY, message = "length")
    @field:Valid
    val history: List<CoachTurnDto> = emptyList(),
) {
    companion object {
        const val MAX_QUESTION_LENGTH = 1_000
        const val MAX_TURN_LENGTH = 8_000

        /** Ten questions and their answers. */
        const val MAX_HISTORY = 20
    }
}

/** SSE `delta`: the next piece of the answer, to append. */
data class CoachDeltaDto(
    val text: String,
)

/** SSE `done`: the answer is complete. */
data class CoachDoneDto(
    /** Coach questions the asker has left on the round (EG-807). */
    val remainingQuestions: Int,
) {
    /**
     * The same number under its EG-794 name, while a client that reads only
     * that one may still be open somewhere. There is no free allowance any
     * more; it is the round's questions.
     */
    val remainingFreeQuestions: Int
        get() = remainingQuestions
}

/**
 * SSE `error`: the answer failed after the stream had opened. Whatever `delta`
 * text came before it is not an answer and is dropped. The question was not
 * counted, so [remainingQuestions] is what it was before it.
 */
data class CoachStreamErrorDto(
    /** `COACH_REFUSED` (the model declined) or `COACH_FAILED` (anything else). */
    val error: String,
    val message: String,
    val remainingQuestions: Int,
) {
    /** [remainingQuestions] under its EG-794 name; see [CoachDoneDto.remainingFreeQuestions]. */
    val remainingFreeQuestions: Int
        get() = remainingQuestions
}
