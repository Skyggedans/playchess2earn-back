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
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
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
    fun `no ids means no query at all`() {
        assertThat(service.rowsByIds(emptyList())).isEmpty()
        assertThat(mockingDetails(tournamentRepository).invocations).isEmpty()
    }

    private fun callsTo(target: Any, name: String) =
        mockingDetails(target).invocations.filter { it.method.name == name }

    /** Mockito's `any()` hands back null, which a non-null Kotlin parameter rejects. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun tournament(id: String, visibility: TournamentVisibility): Tournament {
        val now = Instant.parse("2026-08-24T12:00:00Z")

        return Tournament(
            id = id,
            name = "Friday Night Blitz",
            slug = "fnb$id",
            visibility = visibility,
            status = TournamentStatus.SCHEDULED,
            organizer = User(id = 1, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
            variant = GameVariant.CLASSIC,
            speed = Speed.BLITZ,
            startsAt = now,
            endsAt = now.plusSeconds(3600),
            durationMins = 60,
        )
    }
}
