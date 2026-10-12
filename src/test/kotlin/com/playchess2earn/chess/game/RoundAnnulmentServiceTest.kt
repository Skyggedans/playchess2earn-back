package com.playchess2earn.chess.game

import com.playchess2earn.chess.GameRule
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
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.cache.Cache
import org.springframework.cache.CacheManager
import java.math.BigDecimal
import java.time.Instant

/**
 * A round won by a player a fair-play verdict found guilty counts nowhere —
 * neither in the series score nor in head-to-head — and counts again when the
 * verdict is overturned on appeal (EG-445). The mark carries the case's id, so
 * an overturn lifts exactly its own.
 *
 * Against Postgres since EG-549: the score is counted from the rounds by the
 * database, under the game's row lock the verdict takes first.
 */
class RoundAnnulmentServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var games: GameRepository

    @Autowired private lateinit var rounds: GameRoundRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val cacheManager = mock(CacheManager::class.java)
    private val cache = mock(Cache::class.java)

    private lateinit var service: RoundAnnulmentService
    private lateinit var alice: User
    private lateinit var bob: User

    @BeforeEach
    fun setUp() {
        alice = users.save(User(email = "annul-alice@example.com", nickname = "annulalice", roles = listOf(UserRole.USER)))
        bob = users.save(User(email = "annul-bob@example.com", nickname = "annulbob", roles = listOf(UserRole.USER)))

        given(cacheManager.getCache("games_cache")).willReturn(cache)

        service =
            RoundAnnulmentService(
                gameRepository = games,
                gameRoundRepository = rounds,
                cacheManager = cacheManager,
                gameService = mock(GameService::class.java),
            )
    }

    @Test
    @GameRule("GR-SCORE-11")
    fun `a round won by a player found guilty counts nowhere until the verdict is overturned`() {
        series()

        assertThat(service.annulWonBy(caseId = 9L, gameId = GAME, roundNumber = 1, accusedNickname = alice.nickname)).isTrue()

        assertThat(roundOne().annulledByCaseId).isEqualTo(9L)
        assertThat(score()).isEqualTo(SeriesScoreCounters(white = 0, black = 1))

        service.restoreAnnulledBy(9L)

        assertThat(roundOne().annulledByCaseId).isNull()
        assertThat(score()).isEqualTo(SeriesScoreCounters(white = 1, black = 1))
    }

    @Test
    fun `a free game's round is taken out the same way`() {
        series(bet = BigDecimal.ZERO)

        assertThat(service.annulWonBy(9L, GAME, 1, alice.nickname)).isTrue()
        assertThat(roundOne().annulledByCaseId).isEqualTo(9L)
        assertThat(score()).isEqualTo(SeriesScoreCounters(white = 0, black = 1))
    }

    @Test
    fun `a round the accused did not win stays counted`() {
        series()

        assertThat(service.annulWonBy(9L, GAME, 2, alice.nickname)).isFalse()

        assertThat(rounds.findByGameIdAndNumber(GAME, 2)!!.annulledByCaseId).isNull()
        assertThat(score()).`as`("not recounted").isEqualTo(STORED)
    }

    @Test
    fun `a drawn or voided round has no winner to take it from`() {
        series(first = GameStatus.DRAW to null, second = GameStatus.CANCEL to GameSide.WHITE)

        assertThat(service.annulWonBy(9L, GAME, 1, alice.nickname)).isFalse()
        assertThat(service.annulWonBy(9L, GAME, 2, alice.nickname)).isFalse()
        assertThat(score()).`as`("not recounted").isEqualTo(STORED)
    }

    @Test
    fun `a round another case already took out keeps that case's mark`() {
        series(firstAnnulledBy = 5L)

        assertThat(service.annulWonBy(9L, GAME, 1, alice.nickname)).isFalse()
        assertThat(roundOne().annulledByCaseId).isEqualTo(5L)
    }

    @Test
    fun `a round another verdict marked since it was read is left to that verdict`() {
        series()

        // Read unmarked; the other verdict's mark lands after, past this context.
        val read = roundOne()

        entityManager
            .createNativeQuery("update game_rounds set annulled_by_case_id = 5 where game_id = :game and number = 1")
            .setParameter("game", GAME)
            .executeUpdate()

        assertThat(service.annulWonBy(9L, GAME, 1, alice.nickname)).isFalse()

        assertThat(read.annulledByCaseId).isNull()
        entityManager.clear()
        assertThat(roundOne().annulledByCaseId).isEqualTo(5L)
        assertThat(score()).`as`("not recounted").isEqualTo(STORED)
    }

    @Test
    fun `the cached frame of the game is dropped, so the next one carries the new score`() {
        series()

        service.annulWonBy(9L, GAME, 1, alice.nickname)

        verify(cache).evict(GAME)
    }

    @Test
    fun `an overturn names the rounds it put back`() {
        series(firstAnnulledBy = 9L)

        assertThat(service.restoreAnnulledBy(9L)).containsExactly(GameRoundId(GAME, 1))
    }

    private fun roundOne(): GameRound = rounds.findByGameIdAndNumber(GAME, 1)!!

    /** The series score on the games row, read again from the database. */
    private fun score(): SeriesScoreCounters {
        entityManager.flush()
        entityManager.clear()

        return games.findSeriesScore(GAME)
    }

    /**
     * Alice white and bob black in both rounds; by default alice won round 1
     * and bob round 2 — one each until a verdict says otherwise. The row's
     * counters read [STORED], which no recount gives: a test can tell whether
     * one ran.
     */
    private fun series(
        bet: BigDecimal = BigDecimal.TEN,
        first: Pair<GameStatus, GameSide?> = GameStatus.RESIGN to GameSide.WHITE,
        second: Pair<GameStatus, GameSide?> = GameStatus.RESIGN to GameSide.BLACK,
        firstAnnulledBy: Long? = null,
    ) {
        val game =
            Game(
                id = GAME,
                lobby =
                    LobbyGame(
                        id = GAME,
                        bet = bet,
                        timeLimit = GameTimeLimit.LIMITED,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = alice.nickname,
                        type = GameType.PUBLIC,
                        creator = alice,
                        whitePlayer = alice,
                        blackPlayer = bob,
                    ).also { entityManager.persist(it) },
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = second.first,
                winnerSide = second.second,
                currentRoundNumber = 2,
                whitePlayerNickname = alice.nickname,
                blackPlayerNickname = bob.nickname,
                whitePlayerScore = STORED.white,
                blackPlayerScore = STORED.black,
            )

        entityManager.persist(game)
        entityManager.persist(round(game, 1, first).also { it.annulledByCaseId = firstAnnulledBy })
        entityManager.persist(round(game, 2, second))
        entityManager.flush()
        entityManager.clear()
    }

    private fun round(
        game: Game,
        number: Int,
        outcome: Pair<GameStatus, GameSide?>,
    ) = GameRound(game = game, number = number, status = outcome.first).also {
        it.winnerSide = outcome.second
        it.endedAt = Instant.now()
        it.whitePlayerId = alice.id
        it.blackPlayerId = bob.id
        it.whitePlayerNickname = alice.nickname
        it.blackPlayerNickname = bob.nickname
    }

    private companion object {
        const val GAME = "annul1"
        val STORED = SeriesScoreCounters(white = 7, black = 7)
    }
}
