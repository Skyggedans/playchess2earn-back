package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.puzzle.dto.PuzzleLeaderboardRowDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import java.math.BigDecimal

/**
 * What the hub assembles from its collaborators: the badge on the viewer's
 * own leaderboard row and the 🔥 on the mode cards.
 *
 * Each collaborator has its own test; these pin the joins. The viewer's row is
 * built at a second construction site from the one the cached top slice uses,
 * and the two must agree about the same player's badge. The popular set is
 * measured by its own cache, and the service is what threads it onto the
 * cards — a `getModes()` that never asked would leave every card dark with
 * every other test green.
 */
class PuzzleQueryServiceHubTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val leaderboardRepository = mock(PuzzleLeaderboardRepository::class.java)
    private val leaderboardCache = mock(PuzzleLeaderboardCache::class.java)
    private val popularityCache = mock(PuzzlePopularityCache::class.java)
    private val puzzleRepository = mock(PuzzleRepository::class.java)
    private val queueService = mock(PuzzleQueueService::class.java)
    private val broadcaster = mock(PuzzleBroadcaster::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val statsService = mock(PuzzleStatsService::class.java)

    private val properties = PuzzleProperties(paidModesEnabled = true)

    private val viewer =
        User(
            id = 7L,
            email = "viewer@example.com",
            nickname = "queens_gambit_irl",
            roles = listOf(UserRole.USER),
        )

    private val service =
        PuzzleQueryService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            attemptRepository = attemptRepository,
            leaderboardRepository = leaderboardRepository,
            leaderboardCache = leaderboardCache,
            popularityCache = popularityCache,
            puzzleRepository = puzzleRepository,
            queueService = queueService,
            broadcaster = broadcaster,
            ratingService = ratingService,
            statsService = statsService,
            mapper = PuzzleMapper(properties, mock(PuzzleRatingService::class.java)),
            properties = properties,
            moneyProperties = MoneyProperties(enforce = true),
        )

    @BeforeEach
    fun setUp() {
        given(leaderboardRepository.sumEarned(anyInt(), anyLong())).willReturn(BigDecimal.ZERO)
        given(leaderboardCache.getTopEarners()).willReturn(emptyList())
        given(popularityCache.popularModes()).willReturn(LinkedHashSet())
    }

    // -------------------------------------------------------- the "you" row

    @Test
    fun `the viewer's own row wears the verified title over the tier the rating would give`() {
        // 2176 sits in the FM band; the stored WIM must still be what shows.
        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(row(7L, "queens_gambit_irl", 2176, "WIM"))

        assertThat(service.getLeaderboard(7L).you?.title).isEqualTo("WIM")
    }

    @Test
    fun `an untitled strong viewer wears the tier their rating earns on their own row`() {
        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(row(7L, "untitled_but_strong", 2150))

        assertThat(service.getLeaderboard(7L).you?.title).isEqualTo("FM")
    }

    @Test
    fun `a club-rated viewer wears no badge on their own row`() {
        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(row(7L, "club_player", 1500))

        assertThat(service.getLeaderboard(7L).you?.title).isNull()
    }

    @Test
    fun `the viewer's row and their entry in the top agree about the badge`() {
        // The top slice is resolved by the real cache, the "you" row by the
        // service; a divergence here is the same player wearing two badges.
        val earner = row(7L, "queens_gambit_irl", 2176, "WIM")

        given(leaderboardRepository.findTopEarners(anyInt(), anyInt())).willReturn(listOf(earner))
        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(earner)

        val top = PuzzleLeaderboardCache(leaderboardRepository).getTopEarners()

        given(leaderboardCache.getTopEarners()).willReturn(top)

        val board = service.getLeaderboard(7L)
        val inTop = board.top.single { it.nickname == "queens_gambit_irl" }

        assertThat(board.you).isNotNull()
        assertThat(board.you!!.title).isEqualTo(inTop.title)
        assertThat(board.you).usingRecursiveComparison().ignoringFields("rank").isEqualTo(inTop)
    }

    @Test
    fun `a viewer who earned nothing this week has no row`() {
        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(null)

        assertThat(service.getLeaderboard(7L).you).isNull()
    }

    @Test
    fun `the rank is one more than the number of players who out-earned the viewer`() {
        val earner = row(7L, "queens_gambit_irl", 1500)

        given(leaderboardRepository.findEarnerRow(anyInt(), eq(7L))).willReturn(earner)
        given(leaderboardRepository.countAhead(anyInt(), nn(eq(earner.earned)))).willReturn(11L)

        assertThat(service.getLeaderboard(7L).you).isEqualTo(
            PuzzleLeaderboardRowDto(
                rank = 12,
                nickname = "queens_gambit_irl",
                avatarUrl = null,
                title = null,
                solved = 7L,
                earned = BigDecimal("8.00"),
            ),
        )
    }

    // --------------------------------------------------------- the 🔥 badge

    @Test
    fun `exactly the modes the popularity cache names wear the badge`() {
        given(popularityCache.popularModes()).willReturn(linkedSetOf(PuzzleMode.DUEL, PuzzleMode.RACE))

        val popular = service.getModes().filter { it.popular }.map { it.key }

        assertThat(popular).containsExactlyInAnyOrder(PuzzleMode.DUEL, PuzzleMode.RACE)
        assertThat(service.getModes().map { it.key }).containsExactlyInAnyOrderElementsOf(PuzzleMode.entries)
    }

    @Test
    fun `the popularity cache is asked once per getModes, not once per mode`() {
        given(popularityCache.popularModes()).willReturn(linkedSetOf(PuzzleMode.DUEL))

        service.getModes()

        verify(popularityCache, times(1)).popularModes()
    }

    @Test
    fun `the hub's mode cards carry the same badge`() {
        given(popularityCache.popularModes()).willReturn(linkedSetOf(PuzzleMode.RUSH))
        given(ratingService.ratingOf(7L)).willReturn(1500)

        val hub = service.getHub(viewer)

        assertThat(hub.modes.single { it.popular }.key).isEqualTo(PuzzleMode.RUSH)
    }

    @Test
    fun `a quiet week lights nothing`() {
        assertThat(service.getModes()).noneMatch { it.popular }
    }

    // ---------------------------------------------------------------- fixtures

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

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
