package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.sponsor.dto.SponsorBeaconBatchDto
import com.playchess2earn.chess.sponsor.dto.SponsorBeaconEventDto
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The beacon batch's limits, run through a real validator: nothing else here would catch a wrong position. */
class SponsorBeaconDtoTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun event(brand: String = "nordwing") = SponsorBeaconEventDto(brand = brand, placement = "lobbyRow", kind = "impression")

    @Test
    fun `a batch of twenty is accepted`() {
        assertThat(validator.validate(SponsorBeaconBatchDto(List(20) { event() }))).isEmpty()
    }

    @Test
    fun `a batch of twenty-one is refused`() {
        assertThat(validator.validate(SponsorBeaconBatchDto(List(21) { event() }))).isNotEmpty()
    }

    @Test
    fun `an over-long brand inside a batch is refused`() {
        assertThat(validator.validate(SponsorBeaconBatchDto(listOf(event(brand = "x".repeat(81)))))).isNotEmpty()
    }
}
