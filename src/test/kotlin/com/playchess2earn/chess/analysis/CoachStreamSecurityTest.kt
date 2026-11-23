package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.CoachDeltaDto
import com.playchess2earn.chess.analysis.dto.CoachDoneDto
import com.playchess2earn.chess.shared.security.WebSecurityTestContext
import com.playchess2earn.chess.shared.security.securedMvc
import com.playchess2earn.chess.shared.security.signedInAs
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/**
 * The coach's stream through the app's real security chain (EG-794).
 *
 * An SSE answer ends in an ASYNC dispatch of the same request, which the JWT
 * filter — once per request — does not authenticate again. Without a rule
 * for that dispatch the catch-all refuses it, after the events were written:
 * the stream is cut and the server logs a refusal it can no longer send. The
 * route itself stays closed to a guest, who is never counted against anyone.
 */
@SpringJUnitWebConfig(WebSecurityTestContext::class, CoachStreamSecurityTest.Beans::class)
class CoachStreamSecurityTest {
    /** Answers the coach's route as the real one does: an emitter the model writes into. */
    @RestController
    class StreamingProbe {
        @PostMapping("/game/{gameId}/coach")
        fun ask(): SseEmitter =
            SseEmitter().apply {
                send(SseEmitter.event().name(CoachStreamer.DELTA).data(CoachDeltaDto("Play e5."), MediaType.APPLICATION_JSON))
                send(SseEmitter.event().name(CoachStreamer.DONE).data(CoachDoneDto(1), MediaType.APPLICATION_JSON))
                complete()
            }
    }

    @Configuration
    @Import(StreamingProbe::class)
    class Beans

    @Autowired
    private lateinit var context: WebApplicationContext

    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setUp() {
        mvc = securedMvc(context)
    }

    @Test
    fun `a signed-in player's answer streams to its end`() {
        val started =
            mvc
                .perform(post("/game/g1/coach").signedInAs("USER"))
                .andReturn()

        assertThat(started.request.isAsyncStarted).isTrue()

        val finished = mvc.perform(asyncDispatch(started)).andReturn()

        assertThat(finished.response.status).isEqualTo(200)
        assertThat(finished.response.contentType).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE)
        assertThat(finished.response.contentAsString)
            .contains("event:delta")
            .contains("""data:{"text":"Play e5."}""")
            .contains("event:done")
            .contains("\"remainingQuestions\":1")
            // Under its EG-794 name too, for a client that reads only that one.
            .contains("\"remainingFreeQuestions\":1")
    }

    @Test
    fun `a guest is asked to sign in before anything streams`() {
        val response = mvc.perform(post("/game/g1/coach")).andReturn()

        assertThat(response.request.isAsyncStarted).isFalse()
        assertThat(response.response.status).isEqualTo(401)
    }
}
