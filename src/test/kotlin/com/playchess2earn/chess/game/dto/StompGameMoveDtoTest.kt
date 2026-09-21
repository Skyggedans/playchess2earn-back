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
}
