package com.playchess2earn.chess.game.dto

import com.playchess2earn.chess.game.GameAction
import com.playchess2earn.chess.game.GameInteraction
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The interaction payload off the wire, as the STOMP converter reads it.
 *
 * That converter is the one Spring Boot builds around the application's
 * primary `ObjectMapper` — hand-built, so a key the class does not declare
 * fails the conversion unless the class says otherwise — and a payload that
 * fails conversion is dropped with no error frame: the
 * `@MessageExceptionHandler` sees only `StompException`s. A client one field
 * ahead of the server would find every button dead.
 */
class StompGameInteractionDtoTest {
    private val mapper = JacksonMapper().mapper()

    private fun read(json: String) = mapper.readValue(json, StompGameInteractionDto::class.java)

    @Test
    fun `an older client's payload names no offer and no round`() {
        val payload = read("""{"a":"CONFIRM","i":"DRAW"}""")

        assertThat(payload.action).isEqualTo(GameAction.CONFIRM)
        assertThat(payload.interaction).isEqualTo(GameInteraction.DRAW)
        assertThat(payload.offerId).isNull()
        assertThat(payload.roundNumber).isZero()
    }

    @Test
    fun `an answer names the offer it answers and the round it was sent in`() {
        val payload = read("""{"a":"CANCEL","i":"REMATCH","oid":"6f1c0e2a","rn":2}""")

        assertThat(payload.offerId).isEqualTo("6f1c0e2a")
        assertThat(payload.roundNumber).isEqualTo(2)
    }

    @Test
    fun `a null round arrives as round zero`() {
        assertThat(read("""{"a":"OFFER","i":"RESIGN","oid":null,"rn":null}""").roundNumber).isZero()
    }

    @Test
    fun `a key this build does not know is ignored, not a dropped command`() {
        val payload = read("""{"a":"OFFER","i":"ADD_TIME","rn":1,"r":"8a0d"}""")

        assertThat(payload.interaction).isEqualTo(GameInteraction.ADD_TIME)
        assertThat(payload.roundNumber).isEqualTo(1)
    }
}
