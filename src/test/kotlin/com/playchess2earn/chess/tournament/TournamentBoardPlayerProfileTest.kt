package com.playchess2earn.chess.tournament

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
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
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.time.Instant

/**
 * A board card names each player the way the standings do: their title, their
 * seed rating and their public reputation, so a spectator can tell a titled
 * player or a shaky account at a glance without opening the game (EG-776).
 */
class TournamentBoardPlayerProfileTest {
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val pairingRepository = mock(TournamentPairingRepository::class.java)

    private val service =
        TournamentQueryService(
            mock(TournamentRepository::class.java),
            playerRepository,
            mock(TournamentReminderRepository::class.java),
            pairingRepository,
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
            mock(SponsorBlurbPort::class.java),
        )

    private val tournament = tournament()

    private val white =
        TournamentPlayer(
            tournament = tournament,
            user = user(id = 2, nickname = "magnus", title = "GM", reputation = 97),
            seedRating = 2810,
        )

    private val black =
        TournamentPlayer(
            tournament = tournament,
            user = user(id = 3, nickname = "rookie", title = null, reputation = 41),
            seedRating = 1320,
        )

    @Test
    fun `each player on a board carries their title, rating and reputation`() {
        stubOneBoard()

        val board = service.getBoards("t1").single()

        assertThat(board.white.title).isEqualTo("GM")
        assertThat(board.white.reputation).isEqualTo(97)
        assertThat(board.white.rating).isEqualTo(2810)
        assertThat(board.black.title).isNull()
        assertThat(board.black.reputation).isEqualTo(41)
        assertThat(board.black.rating).isEqualTo(1320)
    }

    @Test
    fun `the title and reputation reach the wire under their own names`() {
        stubOneBoard()

        val json = ObjectMapper().valueToTree<JsonNode>(service.getBoards("t1").single())

        assertThat(json["white"]["title"].asText()).isEqualTo("GM")
        assertThat(json["white"]["reputation"].asInt()).isEqualTo(97)
        assertThat(json["black"]["title"].isNull).isTrue()
    }

    private fun stubOneBoard() {
        given(pairingRepository.findAllByTournamentIdAndFinishedAtIsNull("t1")).willReturn(
            listOf(
                TournamentPairing(
                    tournament = tournament,
                    gameId = "g1",
                    sequence = 1,
                    boardNumber = 1,
                    whiteUserId = 2,
                    blackUserId = 3,
                    startedAt = Instant.parse("2026-09-14T18:05:00Z"),
                ),
            ),
        )
        given(playerRepository.findAllByTournamentId("t1")).willReturn(listOf(white, black))
        given(playerRepository.findRanked(anyString(), anyPageable())).willReturn(PageImpl(listOf(white, black)))
    }

    /** Mockito's matcher answers null, which a Kotlin non-null parameter refuses. */
    private fun anyPageable(): Pageable = any(Pageable::class.java) ?: PageRequest.of(0, 1)

    private fun user(
        id: Long,
        nickname: String,
        title: String?,
        reputation: Int,
    ) = User(
        id = id,
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
        title = title,
        reputation = reputation,
    )

    private fun tournament(): Tournament {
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
        )
    }
}
