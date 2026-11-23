package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.CoachDeltaDto
import com.playchess2earn.chess.analysis.dto.CoachDoneDto
import com.playchess2earn.chess.analysis.dto.CoachQuestionDto
import com.playchess2earn.chess.analysis.dto.CoachStreamErrorDto
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.MediaType
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.stereotype.Component
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.util.concurrent.RejectedExecutionException

/**
 * The coach's answer as Server-Sent Events (EG-794): `delta` events with the
 * text as it is written, then one `done`, or one `error` instead.
 *
 * The question is checked and counted on the request thread, so a refusal is
 * the ordinary JSON error before any stream opens; the model is called on
 * [coachExecutor], never on a servlet thread.
 */
@Component
class CoachStreamer(
    private val coach: GameCoachService,
    private val properties: CoachProperties,
    @param:Qualifier("coachExecutor") private val coachExecutor: ThreadPoolTaskExecutor,
) {
    fun ask(
        gameId: String,
        userId: Long,
        body: CoachQuestionDto,
    ): SseEmitter {
        val session = coach.open(gameId, userId, body)
        val emitter = SseEmitter(properties.streamTimeoutMs)

        try {
            coachExecutor.execute { coach.answer(session, EmitterSink(emitter)) }
        } catch (_: RejectedExecutionException) {
            val _ = coach.refund(session)

            throw coach.unavailable()
        }

        return emitter
    }

    private class EmitterSink(
        private val emitter: SseEmitter,
    ) : CoachSink {
        override fun delta(text: String) = send(DELTA, CoachDeltaDto(text))

        override fun done(remainingFreeQuestions: Int) {
            send(DONE, CoachDoneDto(remainingFreeQuestions))
            emitter.complete()
        }

        override fun error(
            code: String,
            message: String,
            remainingFreeQuestions: Int,
        ) {
            send(ERROR, CoachStreamErrorDto(code, message, remainingFreeQuestions))
            emitter.complete()
        }

        private fun send(
            name: String,
            payload: Any,
        ) {
            try {
                emitter.send(SseEmitter.event().name(name).data(payload, MediaType.APPLICATION_JSON))
            } catch (e: IOException) {
                throw CoachClientGoneException(e)
            } catch (e: IllegalStateException) {
                // Already completed: timed out, or the client's connection dropped.
                throw CoachClientGoneException(e)
            }
        }
    }

    companion object {
        const val DELTA = "delta"
        const val DONE = "done"
        const val ERROR = "error"
    }
}
