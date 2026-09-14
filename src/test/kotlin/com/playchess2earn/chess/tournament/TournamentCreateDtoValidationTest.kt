package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import jakarta.validation.Validation
import jakarta.validation.Validator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * The create payload's own constraints — the ones that run before the service
 * ever sees the request, so a mistake here is a 400 with a field name rather
 * than a sentence.
 */
class TournamentCreateDtoValidationTest {
    private val validator: Validator = Validation.buildDefaultValidatorFactory().validator

    @ParameterizedTest
    @ValueSource(strings = ["#c9d645", "#C9D645", "#000000", "#FfFfFf"])
    fun `a six-digit hex colour is a valid sponsor accent`(accent: String) {
        assertThat(validator.validate(dto(sponsorAccent = accent))).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "c9d645", // no hash
            "#c9d", // shorthand
            "#c9d64", // five digits
            "#c9d6455", // seven digits
            "#c9d64g", // not hex
            "yellow", // a name
            "#c9d645 ", // trailing space
        ],
    )
    fun `anything but rrggbb is refused as an accent, never coerced`(accent: String) {
        val violations = validator.validate(dto(sponsorAccent = accent))

        assertThat(violations).anyMatch {
            it.propertyPath.toString() == "sponsorAccent" && it.message == "must be a #rrggbb colour"
        }
    }

    @Test
    fun `no accent at all is fine`() {
        assertThat(validator.validate(dto(sponsorAccent = null))).isEmpty()
    }

    private fun dto(sponsorAccent: String?) =
        TournamentCreateDto(
            name = "Friday Night Blitz",
            startsAt = 1_800_000_000_000L,
            durationMins = 60,
            sponsorAccent = sponsorAccent,
        )
}
