package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.follow.FollowRepository
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameViewerCountService
import com.playchess2earn.chess.rating.RatingHistoryRepository
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Instant

/**
 * The rows a brand's own campaign screen is built from.
 *
 * The claim worth a test is the one a reviewer would stop on: [rowsByIds]
 * deliberately does **not** filter by visibility, where its sibling
 * [TournamentQueryService.sponsorRows] does. The sibling feeds a page the world
 * reads; this one answers for a campaign's own event list, where hiding a
 * private event from the brand that paid for it is the bug.
 */
class TournamentSponsorRowsTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)

    private val service = TournamentQueryService(
        tournamentRepository,
        playerRepository,
        mock(TournamentReminderRepository::class.java),
        mock(TournamentPairingRepository::class.java),
        mock(TournamentEntrantResolver::class.java),
        mock(UserRepository::class.java),
        mock(TournamentMapper::class.java),
        mock(TournamentBroadcaster::class.java),
        mock(GameRepository::class.java),
        mock(FollowRepository::class.java),
        mock(GameViewerCountService::class.java),
        mock(TournamentVisitService::class.java),
        mock(UserRatingRepository::class.java),
        mock(RatingHistoryRepository::class.java),
        mock(SponsorBlurbPort::class.java),
    )

    @Test
    fun `a private event the brand paid for is returned, not hidden from it`() {
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(listOf(tournament("t1", TournamentVisibility.PRIVATE)))

        val rows = service.rowsByIds(listOf("t1"))

        assertThat(rows).singleElement().satisfies({
            assertThat(it.id).isEqualTo("t1")
            assertThat(it.name).isEqualTo("Friday Night Blitz")
        })
    }

    @Test
    fun `the whole list costs three queries, not one per event`() {
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(
                listOf(
                    tournament("t1", TournamentVisibility.PUBLIC),
                    tournament("t2", TournamentVisibility.PRIVATE),
                    tournament("t3", TournamentVisibility.PUBLIC),
                ),
            )

        service.rowsByIds(listOf("t1", "t2", "t3"))

        assertThat(callsTo(tournamentRepository, "findAllById")).hasSize(1)
        assertThat(callsTo(tournamentRepository, "findWinners")).hasSize(1)
        assertThat(callsTo(playerRepository, "countsByTournamentIds")).hasSize(1)
    }

    @Test
    fun `a row says when its event ends, and shows its winner's avatar beside the nickname`() {
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(listOf(tournament("t1", TournamentVisibility.PUBLIC, TournamentStatus.COMPLETED)))
        given(tournamentRepository.findWinners(nn(anyCollection())))
            .willReturn(listOf(winner("t1", "e2eWhite", "https://cdn.example.com/a/1.png")))

        val row = service.rowsByIds(listOf("t1")).single()

        assertThat(row.endsAt).isEqualTo(Instant.parse("2026-08-24T13:00:00Z"))
        assertThat(row.winnerNickname).isEqualTo("e2eWhite")
        assertThat(row.winnerAvatarUrl).isEqualTo("https://cdn.example.com/a/1.png")
    }

    @Test
    fun `the public page's rows carry the same end and winner's avatar`() {
        given(
            tournamentRepository.findAllBySponsorIdAndVisibilityOrderByStartsAtDesc(
                anyLong(),
                nn(any(TournamentVisibility::class.java)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(tournament("t1", TournamentVisibility.PUBLIC, TournamentStatus.COMPLETED)))
        given(tournamentRepository.findWinners(nn(anyCollection())))
            .willReturn(listOf(winner("t1", "e2eWhite", "https://cdn.example.com/a/1.png")))

        val row = service.sponsorRows(42L).single()

        assertThat(row.endsAt).isEqualTo(Instant.parse("2026-08-24T13:00:00Z"))
        assertThat(row.winnerAvatarUrl).isEqualTo("https://cdn.example.com/a/1.png")
    }

    @Test
    fun `a winner with no avatar reads null, and an event nobody won has neither`() {
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(
                listOf(
                    tournament("won", TournamentVisibility.PUBLIC, TournamentStatus.COMPLETED),
                    tournament("open", TournamentVisibility.PUBLIC),
                ),
            )
        given(tournamentRepository.findWinners(nn(anyCollection())))
            .willReturn(listOf(winner("won", "e2eWhite", avatarUrl = null)))

        val rows = service.rowsByIds(listOf("won", "open")).associateBy { it.id }

        assertThat(rows.getValue("won").winnerNickname).isEqualTo("e2eWhite")
        assertThat(rows.getValue("won").winnerAvatarUrl).isNull()
        assertThat(rows.getValue("open").winnerNickname).isNull()
        assertThat(rows.getValue("open").winnerAvatarUrl).isNull()
    }

    @Test
    fun `the avatar rides on the winners query, not a query of its own`() {
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(
                listOf(
                    tournament("t1", TournamentVisibility.PUBLIC, TournamentStatus.COMPLETED),
                    tournament("t2", TournamentVisibility.PUBLIC, TournamentStatus.COMPLETED),
                ),
            )
        given(tournamentRepository.findWinners(nn(anyCollection())))
            .willReturn(listOf(winner("t1", "a", "https://cdn.example.com/a.png"), winner("t2", "b", null)))

        service.rowsByIds(listOf("t1", "t2"))

        assertThat(callsTo(tournamentRepository, "findWinners")).hasSize(1)
        assertThat(mockingDetails(tournamentRepository).invocations).hasSize(2)
        assertThat(mockingDetails(playerRepository).invocations).hasSize(1)
    }

    @Test
    fun `a row says whether its event is for juniors and what class it is`() {
        // The brand's own screens draw the class chip from these, and the
        // sponsor gates (EG-602) read the same two fields.
        given(tournamentRepository.findAllById(nn(anyCollection())))
            .willReturn(
                listOf(
                    tournament("junior", TournamentVisibility.PUBLIC, youth = true),
                    tournament("open", TournamentVisibility.PUBLIC),
                ),
            )

        val rows = service.rowsByIds(listOf("junior", "open")).associateBy { it.id }

        assertThat(rows.getValue("junior").youth).isTrue()
        assertThat(rows.getValue("junior").eventClass).isEqualTo(EventClass.YOUTH)
        assertThat(rows.getValue("open").youth).isFalse()
        assertThat(rows.getValue("open").eventClass).isEqualTo(EventClass.RATED)
    }

    @Test
    fun `no ids means no query at all`() {
        assertThat(service.rowsByIds(emptyList())).isEmpty()
        assertThat(mockingDetails(tournamentRepository).invocations).isEmpty()
    }

    @Test
    fun `whether a campaign holds a youth event is asked of the database, and never for no events`() {
        given(tournamentRepository.existsByIdInAndYouthTrue(nn(anyCollection())))
            .willAnswer { "junior" in (it.arguments[0] as Collection<*>) }

        assertThat(service.anyYouth(emptyList())).isFalse()
        assertThat(mockingDetails(tournamentRepository).invocations).isEmpty()

        assertThat(service.anyYouth(listOf("open", "junior"))).isTrue()
        assertThat(service.anyYouth(listOf("open"))).isFalse()
    }

    @Test
    fun `a youth event past the row cap still counts, asked a bounded list at a time`() {
        // Unlike rowsByIds, this is not a page of rows: an event past the cap
        // that went unasked would let a money mission onto a youth event.
        given(tournamentRepository.existsByIdInAndYouthTrue(nn(anyCollection())))
            .willAnswer { "t450" in (it.arguments[0] as Collection<*>) }

        assertThat(service.anyYouth((1..450).map { "t$it" })).isTrue()
        assertThat(callsTo(tournamentRepository, "existsByIdInAndYouthTrue"))
            .hasSize(3)
            .allSatisfy({ assertThat(it.arguments[0] as Collection<*>).hasSizeLessThanOrEqualTo(200) })
    }

    @Test
    fun `a brand's scheduled events are asked for as one page of the cap, soonest first, private ones included`() {
        // The campaign builder's list (EG-605): the brand's own events, so
        // unfiltered by visibility like rowsByIds, and in the order the
        // repository returns them, which is the soonest first.
        given(
            tournamentRepository.findAllBySponsorIdAndStatusOrderByStartsAtAscIdAsc(
                anyLong(),
                nn(any(TournamentStatus::class.java)),
                nn(any(Pageable::class.java)),
            ),
        ).willReturn(listOf(tournament("soon", TournamentVisibility.PRIVATE), tournament("later", TournamentVisibility.PUBLIC)))

        val rows = service.scheduledRowsForSponsor(42L)

        assertThat(rows.map { it.id }).containsExactly("soon", "later")

        val asked = callsTo(tournamentRepository, "findAllBySponsorIdAndStatusOrderByStartsAtAscIdAsc").single().arguments

        assertThat(asked[0]).isEqualTo(42L)
        assertThat(asked[1]).isEqualTo(TournamentStatus.SCHEDULED)
        assertThat(asked[2]).isEqualTo(PageRequest.of(0, 200))
        assertThat(callsTo(tournamentRepository, "findAllBySponsorIdAndVisibilityOrderByStartsAtDesc")).isEmpty()
    }

    private fun callsTo(target: Any, name: String) =
        mockingDetails(target).invocations.filter { it.method.name == name }

    /** Mockito's `any()` hands back null, which a non-null Kotlin parameter rejects. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun winner(
        tournamentId: String,
        nickname: String,
        avatarUrl: String?,
    ): TournamentWinnerRow =
        object : TournamentWinnerRow {
            override fun getTournamentId(): String = tournamentId

            override fun getNickname(): String = nickname

            override fun getAvatarUrl(): String? = avatarUrl
        }

    private fun tournament(
        id: String,
        visibility: TournamentVisibility,
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        youth: Boolean = false,
    ): Tournament {
        val now = Instant.parse("2026-08-24T12:00:00Z")

        return Tournament(
            id = id,
            name = "Friday Night Blitz",
            slug = "fnb$id",
            visibility = visibility,
            status = status,
            organizer = User(id = 1, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
            variant = GameVariant.CLASSIC,
            speed = Speed.BLITZ,
            startsAt = now,
            endsAt = now.plusSeconds(3600),
            durationMins = 60,
            youth = youth,
        )
    }
}
