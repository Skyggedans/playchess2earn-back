package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

/**
 * Which modes wear the 🔥 badge.
 *
 * Popularity is measured, not configured: the badge is a claim about what other
 * people are doing, and on a page that takes deposits a hard-coded one would be
 * invented activity. Seated players over the last week decide it, with a floor
 * so that a single dev session cannot light the badge on its own.
 */
class PuzzlePopularityCacheTest {
    private val repository = mock(PuzzleLeaderboardRepository::class.java)

    private val cache = PuzzlePopularityCache(repository)

    @Test
    fun `the two busiest modes are popular`() {
        given(repository.countSeatedByMode(anyInt()))
            .willReturn(listOf(row("TOURNAMENT", 12), row("DUEL", 40), row("RACE", 25)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.DUEL, PuzzleMode.RACE)
    }

    @Test
    fun `a mode under the floor is not popular even when it is the busiest`() {
        given(repository.countSeatedByMode(anyInt())).willReturn(listOf(row("DUEL", 40), row("RACE", 9)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.DUEL)
    }

    @Test
    fun `exactly the floor counts`() {
        given(repository.countSeatedByMode(anyInt())).willReturn(listOf(row("RACE", 10)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.RACE)
    }

    @Test
    fun `a single busy mode is the only popular one`() {
        given(repository.countSeatedByMode(anyInt())).willReturn(listOf(row("DUEL", 40)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.DUEL)
    }

    @Test
    fun `a mode the enum no longer knows is skipped, not a 500`() {
        given(repository.countSeatedByMode(anyInt())).willReturn(listOf(row("BLITZ", 100), row("DUEL", 12)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.DUEL)
    }

    @Test
    fun `a quiet week has no popular mode`() {
        given(repository.countSeatedByMode(anyInt())).willReturn(emptyList())

        assertThat(cache.popularModes()).isEmpty()
    }

    @Test
    fun `the week asked for is the leaderboard's`() {
        given(repository.countSeatedByMode(PuzzleLeaderboardCache.LEADERBOARD_DAYS)).willReturn(listOf(row("DUEL", 40)))

        assertThat(cache.popularModes()).containsExactly(PuzzleMode.DUEL)
    }

    @Test
    fun `the result is a concrete LinkedHashSet whatever its size`() {
        // The Redis mapper stamps the set's own class into the entry; a plain
        // JDK class is the one every reader of that entry agrees on, where a
        // `Collections$SingletonSet` or `kotlin.collections.EmptySet` leans on a
        // module deserialiser being present in whichever JVM reads it back.
        given(repository.countSeatedByMode(anyInt())).willReturn(listOf(row("DUEL", 40)))
        assertThat(cache.popularModes()).isExactlyInstanceOf(LinkedHashSet::class.java)

        given(repository.countSeatedByMode(anyInt())).willReturn(emptyList())
        assertThat(cache.popularModes()).isExactlyInstanceOf(LinkedHashSet::class.java)
    }

    private fun row(
        mode: String,
        players: Long,
    ) = object : PuzzleModeSeatsRow {
        override val mode = mode
        override val players = players
    }
}
