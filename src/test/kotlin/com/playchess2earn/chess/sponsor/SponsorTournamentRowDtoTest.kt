package com.playchess2earn.chess.sponsor

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.tournament.EventClass
import com.playchess2earn.chess.tournament.SponsorTournamentRow
import com.playchess2earn.chess.tournament.TournamentStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * One of a brand's events as the page receives it.
 *
 * The end is what lets a live row count down and a past row say when it
 * finished; the avatar is what puts a face on "won by". Both go out the way
 * every timestamp here does — epoch millis, because there is no JSR-310 module
 * on the wire mapper and an `Instant` would not serialise as a number.
 */
class SponsorTournamentRowDtoTest {
    private val mapper = SponsorMapper()
    private val wire = JacksonMapper().mapper()

    private val startsAt = Instant.parse("2026-08-24T18:00:00Z")
    private val endsAt = Instant.parse("2026-08-24T19:00:00Z")

    @Test
    fun `the end goes out as epoch millis, as the start does`() {
        val dto = mapper.toRowDto(row())

        assertThat(dto.startsAt).isEqualTo(startsAt.toEpochMilli())
        assertThat(dto.endsAt).isEqualTo(endsAt.toEpochMilli())
    }

    @Test
    fun `the winner's avatar goes out beside the nickname`() {
        val dto = mapper.toRowDto(row(winnerNickname = "e2eWhite", winnerAvatarUrl = "https://cdn.example.com/a/1.png"))

        assertThat(dto.winnerNickname).isEqualTo("e2eWhite")
        assertThat(dto.winnerAvatarUrl).isEqualTo("https://cdn.example.com/a/1.png")
    }

    @Test
    fun `no winner, or a winner with no avatar, is null`() {
        assertThat(mapper.toRowDto(row()).winnerAvatarUrl).isNull()
        assertThat(mapper.toRowDto(row(winnerNickname = "e2eWhite")).winnerAvatarUrl).isNull()
    }

    @Test
    fun `on the wire they are endsAt, a number, and winnerAvatarUrl`() {
        val json =
            wire.readTree(
                wire.writeValueAsString(
                    mapper.toRowDto(row(winnerNickname = "e2eWhite", winnerAvatarUrl = "https://cdn.example.com/a/1.png")),
                ),
            )

        assertThat(json["endsAt"].isNumber).isTrue()
        assertThat(json["endsAt"].asLong()).isEqualTo(endsAt.toEpochMilli())
        assertThat(json["winnerAvatarUrl"].asText()).isEqualTo("https://cdn.example.com/a/1.png")
    }

    @Test
    fun `on the wire the event says whether it is for juniors, and its class by name`() {
        // A bare ObjectMapper, as the other wire tests: a JSON boolean and the
        // enum's name, which is all the client's class chip reads (EG-602).
        val youth = ObjectMapper().valueToTree<JsonNode>(mapper.toRowDto(row(youth = true, eventClass = EventClass.YOUTH)))
        val rated = ObjectMapper().valueToTree<JsonNode>(mapper.toRowDto(row()))

        assertThat(youth["youth"]?.isBoolean).describedAs("youth is a JSON boolean").isTrue()
        assertThat(youth["youth"]?.asBoolean()).isTrue()
        assertThat(youth["eventClass"]?.asText()).isEqualTo("YOUTH")
        assertThat(rated["youth"]?.asBoolean()).isFalse()
        assertThat(rated["eventClass"]?.asText()).isEqualTo("RATED")
    }

    private fun row(
        winnerNickname: String? = null,
        winnerAvatarUrl: String? = null,
        youth: Boolean = false,
        eventClass: EventClass = EventClass.RATED,
    ) = SponsorTournamentRow(
        id = "t1",
        name = "Nordwing Weekly Arena #11",
        slug = "nwa11",
        speed = Speed.BLITZ,
        timeBaseMs = 180_000,
        timeIncrementMs = 2_000,
        startsAt = startsAt,
        endsAt = endsAt,
        status = TournamentStatus.COMPLETED,
        youth = youth,
        eventClass = eventClass,
        entrants = 2,
        pool = BigDecimal("1500"),
        sponsorBoost = BigDecimal("1500"),
        winnerNickname = winnerNickname,
        winnerAvatarUrl = winnerAvatarUrl,
    )
}
