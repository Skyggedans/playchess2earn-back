package com.playchess2earn.chess.puzzle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal

/**
 * The badge beside a top earner.
 *
 * The board used to hard-code `title = null` while `users.title` already held
 * the verified one, so a WIM on the puzzle board wore nothing and on the
 * players board wore her title. One resolver, `playerTitleLabel`, decides for
 * every board: the verified title first, otherwise the tier the rating earns.
 */
class PuzzleLeaderboardCacheTest {
    private val repository = mock(PuzzleLeaderboardRepository::class.java)

    private val cache = PuzzleLeaderboardCache(repository)

    @Test
    fun `a verified title wins over the tier the rating would give`() {
        // 2176 sits in the FM band; the stored WIM must still be what shows.
        given(repository.findTopEarners(anyInt(), anyInt())).willReturn(listOf(row(7, "queens_gambit_irl", 2176, "WIM")))

        assertThat(cache.getTopEarners().single().title).isEqualTo("WIM")
    }

    @Test
    fun `an untitled strong player wears the tier their rating earns`() {
        given(repository.findTopEarners(anyInt(), anyInt())).willReturn(listOf(row(7, "untitled_but_strong", 2150)))

        assertThat(cache.getTopEarners().single().title).isEqualTo("FM")
    }

    @Test
    fun `a club player wears no badge at all`() {
        given(repository.findTopEarners(anyInt(), anyInt())).willReturn(listOf(row(7, "club_player", 1500)))

        assertThat(cache.getTopEarners().single().title).isNull()
    }

    @Test
    fun `ranks follow the repository's order`() {
        given(repository.findTopEarners(anyInt(), anyInt()))
            .willReturn(listOf(row(1, "first", 1500), row(2, "second", 1500)))

        assertThat(cache.getTopEarners().map { it.rank to it.nickname })
            .containsExactly(1 to "first", 2 to "second")
    }

    private fun row(
        id: Long,
        nickname: String,
        rating: Int,
        title: String? = null,
    ) = object : PuzzleEarnerRow {
        override val userId = id
        override val nickname = nickname
        override val avatarUrl: String? = null
        override val title = title
        override val rating = rating
        override val solved = 7L
        override val earned = BigDecimal("8.00")
    }
}
