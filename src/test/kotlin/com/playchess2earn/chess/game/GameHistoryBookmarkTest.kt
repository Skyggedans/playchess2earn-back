package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.money.FairPlayRefundRepository
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.Tournament
import com.playchess2earn.chess.tournament.TournamentStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Instant

/**
 * Two things a profile's history row was drawing a slot for and never filling:
 * the bookmark star, and the name of the tournament a tournament round was
 * played in.
 *
 * Neither had a column behind it, so the client's "Bookmarks 0" filter could
 * never count anything and the tournament-name branch was never entered. The
 * export endpoint documented the same hole from its own side, which is why it
 * takes ids rather than filters.
 */
class GameHistoryBookmarkTest : PostgresRepositoryTest() {
    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var refunds: FairPlayRefundRepository

    @Autowired private lateinit var history: GameHistoryRepository

    @Autowired private lateinit var bookmarks: GameBookmarkRepository

    private lateinit var service: GameHistoryService
    private lateinit var zoe: User
    private lateinit var rook: User

    private val ended = Instant.parse("2026-10-20T12:00:00Z")

    @BeforeEach
    fun setUp() {
        service = GameHistoryService(history, refunds, bookmarks)
        zoe = persistUser("zoe")
        rook = persistUser("rook")
    }

    @Test
    fun `a game the player bookmarked comes back bookmarked`() {
        finishedGame("plainaaa", tournament = null)
        bookmarks.insertIfAbsent(userId = zoe.id!!, gameId = "plainaaa")

        assertThat(rows().single().isBookmarked).isTrue()
    }

    @Test
    fun `a game nobody bookmarked does not`() {
        finishedGame("plainaaa", tournament = null)

        assertThat(rows().single().isBookmarked).isFalse()
    }

    @Test
    fun `somebody else's bookmark is not this player's`() {
        finishedGame("plainaaa", tournament = null)
        bookmarks.insertIfAbsent(userId = rook.id!!, gameId = "plainaaa")

        assertThat(rows().single().isBookmarked).isFalse()
    }

    @Test
    fun `a tournament round names its tournament`() {
        val tournament = persistTournament("Nordwing Open")
        finishedGame("tourneya", tournament = tournament)

        val row = rows().single()

        assertThat(row.isTournament).isTrue()
        assertThat(row.tournamentName).isEqualTo("Nordwing Open")
    }

    @Test
    fun `an ordinary game names no tournament`() {
        finishedGame("plainaaa", tournament = null)

        assertThat(rows().single().tournamentName).isNull()
    }

    private fun rows() = service.history(zoe.id!!)

    private fun persistUser(nickname: String): User {
        val user =
            User(
                email = "$nickname@example.test",
                nickname = nickname,
                roles = listOf(UserRole.USER),
            )

        entityManager.persist(user)
        entityManager.flush()

        return user
    }

    private fun persistTournament(name: String): Tournament {
        val tournament =
            Tournament(
                name = name,
                slug = name.lowercase().replace(' ', '-'),
                status = TournamentStatus.COMPLETED,
                organizer = zoe,
                speed = Speed.BLITZ,
                startsAt = ended.minusSeconds(3600),
                endsAt = ended,
                durationMins = 60,
            )

        entityManager.persist(tournament)
        entityManager.flush()

        return tournament
    }

    private fun finishedGame(
        id: String,
        tournament: Tournament?,
    ) {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 300_000,
                timeIncrement = 0,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = zoe,
                blackPlayer = rook,
                creatorNickname = zoe.nickname,
                type = if (tournament == null) GameType.PUBLIC else GameType.TOURNAMENT,
                creator = zoe,
                tournamentId = tournament?.id,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = zoe.nickname,
                blackPlayerNickname = rook.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.FINISH,
                winnerSide = GameSide.WHITE,
                currentRoundNumber = 1,
                durationMs = 60_000,
            )

        entityManager.persist(game)

        entityManager.persist(
            GameRound(
                game = game,
                number = 1,
                status = GameStatus.FINISH,
                winnerSide = GameSide.WHITE,
                whitePlayerId = zoe.id,
                blackPlayerId = rook.id,
                whitePlayerNickname = zoe.nickname,
                blackPlayerNickname = rook.nickname,
                endedAt = ended,
            ),
        )

        entityManager.flush()
        entityManager.clear()
    }
}
