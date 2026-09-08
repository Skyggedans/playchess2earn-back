package com.playchess2earn.chess.player

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.web.server.ResponseStatusException

/**
 * The sort contract, from the wire in.
 *
 * Spring builds a `Pageable` from whatever string arrives without checking that
 * the property exists, so an unknown key would reach the repository as a 500 —
 * or, worse, quietly order by something else the day a field with that name is
 * added. Every string the client is allowed to send is written down here, once,
 * and so is the refusal.
 */
class PlayerControllerSortTest {
    @Test
    fun `every wire name resolves to its column`() {
        assertThat(parse("earned", Sort.Direction.DESC))
            .isEqualTo(PlayerSorting(PlayerSortKey.EARNED, Sort.Direction.DESC))
        assertThat(parse("winPct", Sort.Direction.DESC).key).isEqualTo(PlayerSortKey.WIN_PCT)
        assertThat(parse("games", Sort.Direction.DESC).key).isEqualTo(PlayerSortKey.GAMES)
        assertThat(parse("rating", Sort.Direction.DESC).key).isEqualTo(PlayerSortKey.RATING)
        assertThat(parse("joinedAt", Sort.Direction.DESC).key).isEqualTo(PlayerSortKey.JOINED)
    }

    @Test
    fun `direction travels with the key`() {
        assertThat(parse("earned", Sort.Direction.ASC).direction).isEqualTo(Sort.Direction.ASC)
    }

    @Test
    fun `createdAt is still accepted as the newest sort`() {
        // What the shipped Flutter client sends. Dropping it would break the
        // Newest sort on any client deployed before this change.
        assertThat(parse("createdAt", Sort.Direction.DESC).key).isEqualTo(PlayerSortKey.JOINED)
    }

    @Test
    fun `an unsorted request defaults to rating, highest first`() {
        assertThat(PlayerSorting.from(PageRequest.of(0, 12)))
            .isEqualTo(PlayerSorting(PlayerSortKey.RATING, Sort.Direction.DESC))
    }

    @Test
    fun `an unknown key is refused rather than silently ignored`() {
        assertThat(PlayerSortKey.parse("totalWon")).isNull()
        assertThat(PlayerSortKey.parse("nickname")).isNull()
        assertThat(PlayerSortKey.parse("")).isNull()
    }

    @Test
    fun `the read-model keys are the ones the specification has to order`() {
        assertThat(PlayerSortKey.entries.filter { it.isReadModel })
            .containsExactly(PlayerSortKey.EARNED, PlayerSortKey.WIN_PCT, PlayerSortKey.GAMES)
        assertThat(PlayerSortKey.RATING.userProperty).isEqualTo("rating")
        assertThat(PlayerSortKey.JOINED.userProperty).isEqualTo("createdAt")
    }

    @Test
    fun `a refused sort is a bad request, not a server error`() {
        assertThatThrownBy { PlayerSorting.from(PageRequest.of(0, 12, Sort.by(Sort.Direction.DESC, "bogus"))) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("400")
    }

    private fun parse(property: String, direction: Sort.Direction): PlayerSorting =
        PlayerSorting.from(PageRequest.of(0, 12, Sort.by(direction, property)))
}
