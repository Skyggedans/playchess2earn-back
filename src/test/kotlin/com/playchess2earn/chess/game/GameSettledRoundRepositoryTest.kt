package com.playchess2earn.chess.game

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.lobby.LobbyGame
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
import org.springframework.data.domain.PageRequest
import java.math.BigDecimal
import java.util.Date

/**
 * The round a guilty verdict refunds: the last one of the game that settled a
 * real result, read from the round's own record.
 *
 * The `games` row holds only the current round's settlement, and the rematch
 * that opens the next round clears it — so a verdict delivered while round 2
 * was being played used to find nothing at all (EG-434).
 */
class GameSettledRoundRepositoryTest : PostgresRepositoryTest() {
    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var cheat: User
    private lateinit var victim: User

    @BeforeEach
    fun setUp() {
        cheat = users.save(user("cheat"))
        victim = users.save(user("victim"))
    }

    private fun latestSettled(gameId: String) = games.findSettledRounds(gameId, GameStatus.FINISHED, PageRequest.of(0, 1)).firstOrNull()

    private fun namedRound(
        gameId: String,
        number: Int,
    ) = games.findSettledRound(gameId, number, GameStatus.FINISHED)

    @Test
    fun `a round a case names answers for itself, the latest or not`() {
        // EG-489: a case remembers the round it is about, and a verdict on
        // round 1 delivered during round 3 is about round 1.
        val game = board("g1", currentRound = 2, status = GameStatus.TIMEOUT)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.BLACK, settled = true, ratings = -12 to 12)
        round(game, 2, GameStatus.TIMEOUT, winner = GameSide.WHITE, settled = true)

        val parties = namedRound("g1", 1)!!

        assertThat(parties.roundNumber).isEqualTo(1)
        assertThat(parties.winnerSide).isEqualTo(GameSide.BLACK)
        assertThat(parties.whiteRatingDelta).isEqualTo(-12)
        assertThat(parties.blackRatingDelta).isEqualTo(12)
    }

    @Test
    fun `a named round that moved no money still answers, so the verdict can say why it repays nothing`() {
        val game = board("g1", currentRound = 1, status = GameStatus.RESIGN)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = false)

        assertThat(namedRound("g1", 1)!!.settled).isFalse()
    }

    @Test
    fun `a named round with no result does not answer`() {
        val game = board("g1", currentRound = 1, status = GameStatus.CANCEL)

        round(game, 1, GameStatus.CANCEL, winner = null, settled = true)

        assertThat(namedRound("g1", 1)).isNull()
    }

    @Test
    fun `the latest settled round says which round it is`() {
        val game = board("g1", currentRound = 2, status = GameStatus.TIMEOUT)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = true)
        round(game, 2, GameStatus.TIMEOUT, winner = GameSide.WHITE, settled = true)

        assertThat(latestSettled("g1")!!.roundNumber).isEqualTo(2)
    }

    @Test
    fun `a game whose next round has begun answers with the round that settled`() {
        val game = board("g1", currentRound = 2, status = GameStatus.START)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = true)
        round(game, 2, GameStatus.START)

        val parties = latestSettled("g1")

        assertThat(parties).isNotNull
        assertThat(parties!!.winnerSide).isEqualTo(GameSide.WHITE)
        assertThat(parties.stakeAmount).isEqualByComparingTo("10.00")
        assertThat(parties.rakeAmount).isEqualByComparingTo("0.50")
        assertThat(parties.settled).isTrue()
        assertThat(parties.whiteNickname).isEqualTo("cheat")
        assertThat(parties.blackNickname).isEqualTo("victim")
    }

    @Test
    fun `the parties are the ones who sat in the round, not the ones seated now`() {
        // The rematch swapped the colours (EG-501): the game's row has the
        // victim white for round 2, and round 1 was won by the cheat as white.
        val game = board("g1", currentRound = 2, status = GameStatus.START, seats = victim to cheat)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = true, seats = cheat to victim)
        round(game, 2, GameStatus.START, seats = victim to cheat)

        val parties = latestSettled("g1")!!

        assertThat(parties.whiteNickname).isEqualTo("cheat")
        assertThat(parties.blackNickname).isEqualTo("victim")
    }

    @Test
    fun `the latest settled round answers, not the first`() {
        val game = board("g1", currentRound = 2, status = GameStatus.TIMEOUT)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.BLACK, settled = true)
        round(game, 2, GameStatus.TIMEOUT, winner = GameSide.WHITE, settled = true)

        assertThat(latestSettled("g1")!!.winnerSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    fun `an aborted last round does not hide the round that was won`() {
        // An abort stamps the refund (settled, no winner): it is a round with
        // a record, but not a result anybody took money off anybody with.
        val game = board("g1", currentRound = 2, status = GameStatus.CANCEL)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = true)
        round(game, 2, GameStatus.CANCEL, winner = null, settled = true)

        assertThat(latestSettled("g1")!!.winnerSide).isEqualTo(GameSide.WHITE)
    }

    @Test
    fun `a game none of whose rounds settled has no settled round`() {
        val game = board("g1", currentRound = 1, status = GameStatus.RESIGN)

        round(game, 1, GameStatus.RESIGN, winner = GameSide.WHITE, settled = false)

        assertThat(latestSettled("g1")).isNull()
    }

    // ---------------------------------------------------------------- fixtures

    private fun user(nickname: String) =
        User(
            email = "$nickname@example.com",
            nickname = nickname,
            roles = listOf(UserRole.USER),
        )

    private fun board(
        gameId: String,
        currentRound: Int,
        status: GameStatus,
        seats: Pair<User, User> = cheat to victim,
    ): Game {
        val lobby =
            LobbyGame(
                id = gameId,
                bet = BigDecimal.TEN,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                whitePlayer = seats.first,
                blackPlayer = seats.second,
                creatorNickname = cheat.nickname,
                type = GameType.PUBLIC,
                creator = cheat,
            )

        entityManager.persist(lobby)

        val game =
            Game(
                id = gameId,
                lobby = lobby,
                allMoves = emptyList(),
                whitePlayerNickname = seats.first.nickname,
                blackPlayerNickname = seats.second.nickname,
                timeLimit = GameTimeLimit.LIMITED,
                status = status,
                currentRoundNumber = currentRound,
            )

        entityManager.persist(game)
        entityManager.flush()

        return game
    }

    private fun round(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide? = null,
        settled: Boolean? = null,
        seats: Pair<User, User>? = null,
        ratings: Pair<Int, Int>? = null,
    ) {
        entityManager.persist(
            GameRound(
                game = game,
                number = number,
                status = status,
                winnerSide = winner,
                whiteRatingDelta = ratings?.first,
                blackRatingDelta = ratings?.second,
                whitePlayerId = seats?.first?.id,
                blackPlayerId = seats?.second?.id,
                whitePlayerNickname = seats?.first?.nickname,
                blackPlayerNickname = seats?.second?.nickname,
                stakeAmount = settled?.let { BigDecimal("10.00") },
                rakeAmount = settled?.let { if (winner == null) BigDecimal("0.00") else BigDecimal("0.50") },
                settled = settled,
                settledAt = settled?.let { Date() },
            ),
        )
        entityManager.flush()
    }
}
