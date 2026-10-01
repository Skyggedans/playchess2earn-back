package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.config.JacksonMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The move payload off the wire, as the STOMP converter reads it: through the
 * application's primary `ObjectMapper`, which Spring Boot hands that converter
 * (see StompGameInteractionDtoTest for why that matters).
 *
 * The ply number `n` and the round `rn` are checked only when they are there
 * and above zero: older web builds send neither, and the current client
 * serialises a missing ply as an explicit null. Both must arrive as zero — not
 * as a conversion failure, which would drop the move with no error frame to
 * show for it.
 */
class StompGameMoveDtoTest {
    private val mapper: ObjectMapper = JacksonMapper().mapper()

    private fun read(json: String) = mapper.readValue(json, StompGameMoveDto::class.java)

    @Test
    fun `a move without a ply arrives as ply zero`() {
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","tm":0}""").number).isZero()
    }

    @Test
    fun `a move with a null ply arrives as ply zero`() {
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","tm":0,"n":null}""").number).isZero()
    }

    @Test
    fun `a move that names its ply keeps it`() {
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","tm":0,"n":3}""").number).isEqualTo(3)
    }

    @Test
    fun `a move names the round it was played in`() {
        val move = read("""{"f":"e2","t":"e4","u":"e2e4","n":1,"rn":2}""")

        assertThat(move.roundNumber).isEqualTo(2)
    }

    @Test
    fun `a move without a round arrives as round zero`() {
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","n":1}""").roundNumber).isZero()
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","n":1,"rn":null}""").roundNumber).isZero()
    }

    @Test
    fun `the round a client names is not framed back`() {
        // The same class carries a frame's `lm` and `m`; the frame names its
        // round once, as its own `rn`, and the golden frame fixtures pin the
        // rest of the move's keys.
        val framed = mapper.readTree(mapper.writeValueAsString(read("""{"t":"e4","u":"e2e4","n":1,"rn":2}""")))

        assertThat(framed.has("rn")).isFalse()
    }

    @Test
    fun `a key this build does not know is ignored, not a dropped move`() {
        assertThat(read("""{"f":"e2","t":"e4","u":"e2e4","n":1,"rn":1,"r":"8a0d"}""").uci).isEqualTo("e2e4")
    }

    @Test
    fun `a drop arrives with no square to come from`() {
        // Byte for byte what the Flutter client writes: every key, nulls
        // included, and no `tm`.
        val drop = read("""{"f":null,"t":"e3","u":"P@e3","s":null,"p":null,"d":true,"n":5}""")

        assertThat(drop.fromSquare).isNull()
        assertThat(drop.toSquare).isEqualTo("e3")
        assertThat(drop.uci).isEqualTo("P@e3")
        assertThat(drop.number).isEqualTo(5)
    }

    @Test
    fun `a drop from a client that leaves the square out arrives the same`() {
        // The k6 driver and any hand-written client send only what a drop has.
        val drop = read("""{"t":"e3","u":"P@e3","tm":0,"n":5}""")

        assertThat(drop.fromSquare).isNull()
        assertThat(drop.uci).isEqualTo("P@e3")
    }
}
