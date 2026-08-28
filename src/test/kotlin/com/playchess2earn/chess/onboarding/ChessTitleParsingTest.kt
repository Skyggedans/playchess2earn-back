package com.playchess2earn.chess.onboarding

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The title was arriving all along and being thrown away.
 *
 * Both response types are `@JsonIgnoreProperties(ignoreUnknown = true)`, so an
 * undeclared field is silently dropped — which is exactly what was happening,
 * and exactly why nothing failed to warn us. These pin the field's presence,
 * because the failure mode if it is ever removed again is invisible.
 */
class ChessTitleParsingTest {
    private val mapper = jacksonObjectMapper()

    @Test
    fun `a lichess account carries its title alongside the ratings we already read`() {
        val json =
            """
            {"id":"drnykterstein","username":"DrNykterstein","title":"GM",
             "perfs":{"blitz":{"rating":3100,"games":900}}}
            """.trimIndent()

        val account = mapper.readValue(json, LichessAccount::class.java)

        assertThat(account.title).isEqualTo("GM")
        assertThat(account.perfs.blitz?.rating).isEqualTo(3100)
    }

    @Test
    fun `a chess_com profile carries its title too`() {
        val json = """{"username":"hikaru","title":"GM","name":"Hikaru Nakamura"}"""

        val profile = mapper.readValue(json, ChessComProfile::class.java)

        assertThat(profile.title).isEqualTo("GM")
    }

    @Test
    fun `an untitled player is null, not an empty string`() {
        // The overwhelming majority of accounts. A blank would draw an empty
        // badge beside every name on the board.
        assertThat(
            mapper.readValue("""{"username":"someone"}""", LichessAccount::class.java).title,
        ).isNull()

        assertThat(
            mapper.readValue("""{"username":"someone"}""", ChessComProfile::class.java).title,
        ).isNull()
    }
}
