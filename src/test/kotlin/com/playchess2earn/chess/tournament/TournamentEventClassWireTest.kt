package com.playchess2earn.chess.tournament

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * `youth` and `eventClass` as the client reads them (EG-602): on a schedule
 * row, on the tournament page, and in the create body.
 *
 * Read through a bare `ObjectMapper()`, as the other wire tests are: the flag
 * goes out as a JSON boolean and the class as the enum's name, which is what
 * the client's chip decodes (with an `unknown` fallback of its own).
 */
class TournamentEventClassWireTest {
    private val mapper = TournamentMapper()
    private val now = Instant.parse("2026-10-16T12:00:00Z")

    @Test
    fun `a schedule row says whether the event is for juniors and what class it is`() {
        val youth = card(tournament(youth = true))
        val rated = card(tournament(youth = false))

        assertThat(youth["youth"]?.isBoolean).describedAs("youth is a JSON boolean").isTrue()
        assertThat(youth["youth"]?.asBoolean()).isTrue()
        assertThat(youth["eventClass"]?.asText()).isEqualTo("YOUTH")
        assertThat(rated["youth"]?.asBoolean()).isFalse()
        assertThat(rated["eventClass"]?.asText()).isEqualTo("RATED")
    }

    @Test
    fun `the tournament page says the same`() {
        val youth = detail(tournament(youth = true))
        val rated = detail(tournament(youth = false))

        assertThat(youth["youth"]?.isBoolean).describedAs("youth is a JSON boolean").isTrue()
        assertThat(youth["youth"]?.asBoolean()).isTrue()
        assertThat(youth["eventClass"]?.asText()).isEqualTo("YOUTH")
        assertThat(rated["youth"]?.asBoolean()).isFalse()
        assertThat(rated["eventClass"]?.asText()).isEqualTo("RATED")
    }

    @Test
    fun `a create body without youth makes an ordinary event, and with it a youth one`() {
        // The server's own mapper: the body is bound by the Kotlin module, so
        // the field's default is what an older client that never sends it gets.
        val wire = JacksonMapper().mapper()
        val body = """{"name":"Junior Arena","startsAt":1800000000000,"durationMins":60"""

        assertThat(wire.readValue("$body}", TournamentCreateDto::class.java).youth).isFalse()
        assertThat(wire.readValue("""$body,"youth":true}""", TournamentCreateDto::class.java).youth).isTrue()
    }

    private fun card(tournament: Tournament): JsonNode =
        ObjectMapper().valueToTree(
            mapper.toCardDto(tournament, playerCount = 0, joined = false, reminded = false, now = now),
        )

    private fun detail(tournament: Tournament): JsonNode =
        ObjectMapper().valueToTree(
            mapper.toDetailDto(
                tournament = tournament,
                playerCount = 0,
                boardsLive = 0,
                me = null,
                myRank = null,
                pointsToPrizeZone = null,
                prizeChance = null,
                prizeChanceIfWin = null,
                chatOnline = 0,
                winnersByPlace = emptyMap(),
                viewerIsOrganizer = false,
                now = now,
            ),
        )

    private fun tournament(youth: Boolean): Tournament {
        val startsAt = Instant.parse("2026-10-24T18:00:00Z")

        return Tournament(
            name = "Junior Arena",
            slug = "jr7k2p",
            organizer = User(id = 1L, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
            startsAt = startsAt,
            endsAt = startsAt.plusSeconds(3600),
            durationMins = 60,
            youth = youth,
        )
    }
}
