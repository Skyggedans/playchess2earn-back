package com.playchess2earn.chess.game.dto

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder

/**
 * The move payload off the wire, as the STOMP converter reads it.
 *
 * The ply number `n` is checked only when it is there and above zero: older web
 * builds send none, and the current client serialises a missing value as an
 * explicit null. Both must arrive as zero — not as a conversion failure, which
 * would drop the move with no error frame to show for it.
 */
class StompGameMoveDtoTest {
    private val mapper: ObjectMapper = Jackson2ObjectMapperBuilder.json().build()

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
