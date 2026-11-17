package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * The mode card's DTO.
 *
 * The mapper is hand-written so that nothing is copied silently — which cuts
 * both ways: a field can just as silently never be set. `popular` and
 * `available` are the two flags the card decides its look by, so each is
 * pinned against the input that drives it.
 */
class PuzzleMapperTest {
    private val mapper = PuzzleMapper(PuzzleProperties(), mock(PuzzleRatingService::class.java))

    @Test
    fun `a mode in the popular set wears the badge`() {
        val dto = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = true, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.popular).isTrue()
    }

    @Test
    fun `a mode outside the popular set does not`() {
        val dto = mapper.toModeDto(PuzzleMode.RACE, isPaidEnabled = true, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.popular).isFalse()
    }

    @Test
    fun `nothing is popular when nothing is measured`() {
        assertThat(PuzzleMode.entries.map { mapper.toModeDto(it, isPaidEnabled = true, popular = emptySet()) })
            .noneMatch { it.popular }
    }

    @Test
    fun `popularity does not make a switched-off paid mode available`() {
        val dto = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = false, popular = setOf(PuzzleMode.DUEL))

        assertThat(dto.available).isFalse()
        assertThat(dto.popular).isTrue()
    }

    @Test
    fun `availability is untouched by the popular set`() {
        val free = mapper.toModeDto(PuzzleMode.FREE, isPaidEnabled = false, popular = emptySet())
        val duel = mapper.toModeDto(PuzzleMode.DUEL, isPaidEnabled = true, popular = emptySet())

        assertThat(free.available).isTrue()
        assertThat(duel.available).isTrue()
        assertThat(duel.seats).isEqualTo(2)
        assertThat(duel.stakes).isNotEmpty()
    }
}
