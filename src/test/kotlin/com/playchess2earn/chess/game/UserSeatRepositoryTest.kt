package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Which boards hold a player's seat, so that their nickname may not change
 * (EG-696), against Postgres: from a board posted and waiting, through every
 * status its game can still be answered in, to the end of that game.
 */
class UserSeatRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var anna: User
    private lateinit var bella: User

    @BeforeEach
    fun setUp() {
        anna = users.save(user("anna"))
        bella = users.save(user("bella"))
    }

    @Test
    fun `nobody with no board holds a seat`() {
        assertThat(seated(anna)).isFalse()
    }

    @Test
    fun `a posted board still waiting holds its creator's seat`() {
        board("posted", LobbyGameStatus.WAIT, white = null, black = null)

        assertThat(seated(anna)).isTrue()
        assertThat(seated(bella)).isFalse()
    }

    @Test
    fun `a game being played holds both seats`() {
        board("played", LobbyGameStatus.ACCEPTED, white = anna, black = bella, game = GameStatus.PROGRESS)

        assertThat(seated(anna)).isTrue()
        assertThat(seated(bella)).isTrue()
    }

    @Test
    fun `a rematch offer still holds both seats`() {
        board("rematch", LobbyGameStatus.ACCEPTED, white = anna, black = bella, game = GameStatus.OFFER_REMATCH)

        assertThat(seated(bella)).isTrue()
    }

    @Test
    fun `a game that has ended holds nothing`() {
        board("ended", LobbyGameStatus.ACCEPTED, white = anna, black = bella, game = GameStatus.RESIGN)

        assertThat(seated(anna)).isFalse()
        assertThat(seated(bella)).isFalse()
    }

    @Test
    fun `a cancelled board holds nothing`() {
        board("cancelled", LobbyGameStatus.CANCELED, white = null, black = null)

        assertThat(seated(anna)).isFalse()
    }

    @Test
    fun `a board accepted a moment ago with no game yet holds both seats, and an orphan past the window does not`() {
        board("starting", LobbyGameStatus.ACCEPTED, white = anna, black = bella)

        assertThat(seated(bella, since = Date.from(Instant.now().minus(Duration.ofMinutes(2))))).isTrue()
        assertThat(seated(bella, since = Date.from(Instant.now().plus(Duration.ofMinutes(1))))).isFalse()
    }

    private fun seated(
        user: User,
        since: Date = Date.from(Instant.now().minus(Duration.ofMinutes(2))),
    ): Boolean = games.existsOpenSeat(user.id!!, UserSeatAdapter.SEATED, since)

    private fun user(nickname: String) =
        User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER), enabled = true)

    /** A board created by anna, with a game in [game] when one is given. */
    private fun board(
        id: String,
        status: LobbyGameStatus,
        white: User?,
        black: User?,
        game: GameStatus? = null,
    ) {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.ZERO,
                time = 180_000,
                timeIncrement = 2_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.WHITE,
                whitePlayer = white,
                blackPlayer = black,
                creatorNickname = anna.nickname,
                acceptedNickname = black?.nickname,
                type = GameType.PUBLIC,
                creator = anna,
                status = status,
            )

        entityManager.persist(lobby)

        if (game != null) {
            entityManager.persist(
                Game(
                    id = id,
                    lobby = lobby,
                    allMoves = emptyList(),
                    whitePlayerNickname = white?.nickname,
                    blackPlayerNickname = black?.nickname,
                    timeLimit = GameTimeLimit.LIMITED,
                    status = game,
                ),
            )
        }

        entityManager.flush()
        entityManager.clear()
    }
}
