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

/**
 * The live half of who holds a Full seat (GR-PRES-18, EG-639): a recorded
 * board outside tournaments whose game is being played, or which was accepted
 * a moment ago and still waits for its game to be created.
 *
 * A round that has ended holds nothing, whether or not a rematch is offered on
 * it: that offer never expires, and counting it would lock a player out of
 * Full play for as long as their opponent leaves it standing.
 */
class LiveRecordableSeatRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var seats: LiveRecordableSeatAdapter

    private lateinit var alice: User
    private lateinit var bob: User
    private lateinit var carol: User

    @BeforeEach
    fun setUp() {
        seats = LiveRecordableSeatAdapter(games)
        alice = users.save(user("alice"))
        bob = users.save(user("bob"))
        carol = users.save(user("carol"))
    }

    @Test
    fun `a recorded game being played holds its two seats`() {
        game(board("live"), GameStatus.PROGRESS)

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isTrue()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isTrue()
        assertThat(seats.seatedAtLiveRecordableBoard(carol.id!!)).isFalse()
    }

    @Test
    fun `a recorded game that has ended holds nothing, even with a rematch offered`() {
        game(board("ended"), GameStatus.RESIGN, rematchOffered = true)

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isFalse()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isFalse()
    }

    @Test
    fun `an unrecorded game holds nothing`() {
        game(board("off", recordable = false), GameStatus.PROGRESS)

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isFalse()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isFalse()
    }

    @Test
    fun `a recorded arena board holds nothing`() {
        game(board("arena", type = GameType.TOURNAMENT), GameStatus.PROGRESS)

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isFalse()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isFalse()
    }

    @Test
    fun `a board accepted a moment ago holds its seats before its game exists`() {
        board("accepted")

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isTrue()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isTrue()
    }

    @Test
    fun `an accepted board whose game never came holds nothing after two minutes`() {
        board("orphan")
        entityManager
            .createNativeQuery("update lobby set updated_at = updated_at - interval '10 minutes' where id = :id")
            .setParameter("id", "orphan")
            .executeUpdate()

        assertThat(seats.seatedAtLiveRecordableBoard(alice.id!!)).isFalse()
        assertThat(seats.seatedAtLiveRecordableBoard(bob.id!!)).isFalse()
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    /** Alice and Bob's board, accepted; no game row until [game] writes one. */
    private fun board(
        id: String,
        recordable: Boolean = true,
        type: GameType = GameType.PUBLIC,
    ): LobbyGame {
        val lobby =
            LobbyGame(
                id = id,
                bet = BigDecimal.TEN,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = recordable,
                side = GameSideSelection.RANDOM,
                whitePlayer = alice,
                blackPlayer = bob,
                status = LobbyGameStatus.ACCEPTED,
                creatorNickname = alice.nickname,
                acceptedNickname = bob.nickname,
                type = type,
                creator = alice,
            )

        entityManager.persist(lobby)
        entityManager.flush()

        return lobby
    }

    private fun game(
        lobby: LobbyGame,
        status: GameStatus,
        rematchOffered: Boolean? = null,
    ) {
        entityManager.persist(
            Game(
                id = lobby.id,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = alice.nickname,
                blackPlayerNickname = bob.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                rematchOffered = rematchOffered,
            ),
        )

        entityManager.flush()
    }
}
