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
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Instant
import java.util.Optional

/**
 * The sponsor card beside the arena chat shows the brand's own words, read as
 * they stand today rather than snapshotted with the kit at create time.
 */
class TournamentSponsorAboutTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val sponsorPort = mock(SponsorBlurbPort::class.java)

    private val service = TournamentQueryService(
        tournamentRepository,
        mock(TournamentPlayerRepository::class.java),
        mock(TournamentReminderRepository::class.java),
        mock(TournamentPairingRepository::class.java),
        mock(TournamentEntrantResolver::class.java),
        mock(UserRepository::class.java),
        TournamentMapper(),
        mock(TournamentBroadcaster::class.java),
        mock(GameRepository::class.java),
        mock(FollowRepository::class.java),
        mock(GameViewerCountService::class.java),
        mock(TournamentVisitService::class.java),
        mock(UserRatingRepository::class.java),
        mock(RatingHistoryRepository::class.java),
        sponsorPort,
    )

    @Test
    fun aRegisteredBrandsWordsRideOnTheDetail() {
        given(tournamentRepository.findById("t1")).willReturn(Optional.of(tournament(sponsorId = 7)))
        given(sponsorPort.aboutOf(7)).willReturn("Nordic routes, chess on board.")

        assertThat(service.getTournament("t1", viewer = null).sponsorAbout)
            .isEqualTo("Nordic routes, chess on board.")
    }

    @Test
    fun aCreditOnlySponsorHasNoBrandToAsk() {
        given(tournamentRepository.findById("t2")).willReturn(Optional.of(tournament(sponsorId = null)))

        assertThat(service.getTournament("t2", viewer = null).sponsorAbout).isNull()
        verify(sponsorPort, never()).aboutOf(anyLong())
    }

    private fun tournament(sponsorId: Long?): Tournament {
        val now = Instant.parse("2026-09-14T18:00:00Z")

        return Tournament(
            id = "t1",
            name = "Friday Night Blitz",
            slug = "fnb1",
            organizer = User(id = 1, email = "o@example.com", nickname = "organizer", roles = listOf(UserRole.USER)),
            variant = GameVariant.CLASSIC,
            speed = Speed.BLITZ,
            startsAt = now,
            endsAt = now.plusSeconds(3600),
            durationMins = 60,
            sponsorName = "NORDWING",
            sponsorId = sponsorId,
            sponsorSlug = sponsorId?.let { "nordwing" },
        )
    }
}
