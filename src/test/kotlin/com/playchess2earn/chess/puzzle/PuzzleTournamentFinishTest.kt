package com.playchess2earn.chess.puzzle

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveDto
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.time.Instant
import java.util.Optional

/**
 * Finish early (EG-778): one player of a tournament stops, their score frozen
 * where it stands, while the rest of the field plays on to the clock.
 *
 * The session closes and settles only when the last player has finished, or
 * when time runs out — never because one player walked off the board, which
 * is what the old cash-out did to the whole field. The `finished` flag each
 * player now carries is pinned on the REST session and on the STOMP frame
 * both, through a bare [ObjectMapper], the way the client reads them.
 */
class PuzzleTournamentFinishTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val settlementService = mock(PuzzleSettlementService::class.java)
    private val guard = mock(PuzzleGuard::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private val properties = PuzzleProperties()
    private val mapper = PuzzleMapper(properties, ratingService)
    private val broadcaster = PuzzleBroadcaster(eventPublisher, ratingService)
    private val json = ObjectMapper()

    private val service =
        PuzzleService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            attemptRepository = attemptRepository,
            selector = mock(PuzzleSelector::class.java),
            validator = PuzzleValidator(),
            ratingService = ratingService,
            statsService = mock(PuzzleStatsService::class.java),
            settlementService = settlementService,
            queueService = mock(PuzzleQueueService::class.java),
            broadcaster = broadcaster,
            guard = guard,
            moneyService = mock(MoneyService::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            mapper = mapper,
            properties = properties,
            moneyProperties = MoneyProperties(enforce = true),
            transformPicker = PuzzleTransformPicker(java.util.Random(1)),
            consentService = consentingPlayers(),
        )

    private val you = user(1L)
    private val rival = user(2L)
    private val third = user(3L)

    private val puzzle =
        Puzzle(
            id = 7L,
            lichessId = "seed0001",
            fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
            solutionUci = "a1a8",
            plyCount = 1,
            rating = 1200,
            ratingDev = 100,
            themes = "backRank mateIn1",
            sortKey = 0.5,
        )

    private lateinit var stored: PuzzleSession
    private val seats = linkedMapOf<Long, PuzzleSessionPlayer>()

    @BeforeEach
    fun setUp() {
        stored =
            PuzzleSession(
                id = "t1",
                mode = PuzzleMode.TOURNAMENT,
                status = PuzzleSessionStatus.RUNNING,
                stake = BigDecimal("5"),
                pot = BigDecimal("15"),
                seats = 3,
                startedAt = Instant.now().minusSeconds(30),
                deadlineAt = Instant.now().plusSeconds(150),
            )

        listOf(you, rival, third).forEachIndexed { index, user ->
            seats[user.id!!] = PuzzleSessionPlayer(id = 10L + index, session = stored, user = user, seat = index, score = 30 - index * 10)
        }

        given(sessionRepository.findById("t1")).willAnswer { Optional.of(stored) }
        given(sessionRepository.save(nn(any(PuzzleSession::class.java)))).willAnswer {
            stored = it.arguments[0] as PuzzleSession
            stored
        }
        given(playerRepository.findBySessionId("t1")).willAnswer { seats.values.toList() }
        given(playerRepository.findBySessionIdAndUserId(nn(anyString()), nn(any(Long::class.java)))).willAnswer {
            seats[it.arguments[1] as Long]
        }
        given(playerRepository.save(nn(any(PuzzleSessionPlayer::class.java)))).willAnswer {
            val saved = it.arguments[0] as PuzzleSessionPlayer

            seats[saved.user.id!!] = saved
            saved
        }
        given(playerRepository.countBySessionIdAndFinishedAtIsNull("t1")).willAnswer {
            seats.values.count { it.finishedAt == null }.toLong()
        }
        given(attemptRepository.save(nn(any(PuzzleAttempt::class.java)))).willAnswer { it.arguments[0] }
        given(attemptRepository.findByPlayerIdAndOrdinal(10L, 0)).willReturn(
            PuzzleAttempt(id = 5L, player = seats.getValue(1L), puzzle = puzzle, user = you, ordinal = 0, servedAt = Instant.now()),
        )
        given(ratingService.ratingsOf(nn(any()))).willReturn(emptyMap())
    }

    @Test
    fun `finishing early freezes that player and leaves the session running for the others`() {
        val dto = service.finish(you, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.RUNNING)
        assertThat(seats.getValue(1L).finishedAt).isNotNull()
        assertThat(seats.getValue(1L).score).isEqualTo(30)
        assertThat(seats.getValue(2L).finishedAt).isNull()
        verify(settlementService, never()).settle(anyString())
        verify(guard, never()).releaseActiveSession(1L)
    }

    @Test
    fun `the session names who has finished on every player`() {
        val tree: JsonNode = json.valueToTree(service.finish(you, "t1"))
        val flags = tree.get("players").map { it.get("nickname").asText() to it.get("finished").asBoolean() }

        assertThat(flags).containsExactly("player1" to true, "player2" to false, "player3" to false)
    }

    @Test
    fun `the scoreboard broadcast carries the finished flag to the rest of the field`() {
        service.finish(you, "t1")

        val tree: JsonNode = json.valueToTree(broadcaster.toStompDto(stored, seats.values.toList()))
        val flags = tree.get("players").map { it.get("nickname").asText() to it.get("finished").asBoolean() }

        assertThat(flags).containsExactly("player1" to true, "player2" to false, "player3" to false)
        verify(eventPublisher, atLeastOnce()).publishEvent(nn(any(Any::class.java)))
    }

    @Test
    fun `finishing twice is the same as finishing once`() {
        service.finish(you, "t1")
        val first = seats.getValue(1L).finishedAt

        val again = service.finish(you, "t1")

        assertThat(seats.getValue(1L).finishedAt).isEqualTo(first)
        assertThat(again.status).isEqualTo(PuzzleSessionStatus.RUNNING)
    }

    @Test
    fun `a player who has finished may not move any more`() {
        service.finish(you, "t1")

        assertThatThrownBy { service.move(you, "t1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("already finished this session")
        assertThat(seats.getValue(1L).score).isEqualTo(30)
    }

    @Test
    fun `a player who has finished may not take a hint`() {
        service.finish(you, "t1")

        assertThatThrownBy { service.hint(you, "t1", ordinal = 0) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("already finished this session")
    }

    @Test
    fun `a finished player leaving does not abandon the field`() {
        service.finish(you, "t1")

        val dto = service.leave(you, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.RUNNING)
        assertThat(stored.status).isEqualTo(PuzzleSessionStatus.RUNNING)
    }

    @Test
    fun `one of three players leaving a running tournament keeps the other two playing`() {
        val dto = service.leave(you, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.RUNNING)
        assertThat(stored.status).isEqualTo(PuzzleSessionStatus.RUNNING)
        assertThat(seats.getValue(1L).finishedAt).isNotNull()
        assertThat(seats.getValue(1L).score).isEqualTo(30)
        assertThat(seats.getValue(2L).finishedAt).isNull()
        assertThat(seats.getValue(3L).finishedAt).isNull()
        verify(settlementService, never()).settle(anyString())
        verify(guard, never()).clearDeadline(anyString())
    }

    @Test
    fun `the last player to leave a running tournament closes and settles it`() {
        service.leave(you, "t1")
        service.finish(rival, "t1")

        verify(settlementService, never()).settle(anyString())

        val dto = service.leave(third, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.FINISHED)
        verify(settlementService).settle("t1")
    }

    @Test
    fun `a tournament cannot be cashed out for the whole field`() {
        assertThatThrownBy { service.cashOut(you, "t1") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("A tournament cannot be cashed out")
        assertThat(stored.status).isEqualTo(PuzzleSessionStatus.RUNNING)
        assertThat(seats.values.map { it.finishedAt }).containsOnlyNulls()
        verify(settlementService, never()).settle(anyString())
    }

    @Test
    fun `a single-player rush can still be cashed out`() {
        stored =
            PuzzleSession(
                id = "t1",
                mode = PuzzleMode.RUSH,
                status = PuzzleSessionStatus.RUNNING,
                stake = BigDecimal("5"),
                startedAt = Instant.now().minusSeconds(30),
                deadlineAt = Instant.now().plusSeconds(150),
            )

        val dto = service.cashOut(you, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.FINISHED)
        verify(settlementService).settle("t1")
    }

    @Test
    fun `the last player to finish closes and settles the session`() {
        service.finish(you, "t1")
        service.finish(rival, "t1")

        verify(settlementService, never()).settle(anyString())

        val dto = service.finish(third, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.FINISHED)
        verify(settlementService).settle("t1")
        verify(guard).releaseActiveSession(1L)
        verify(guard).releaseActiveSession(2L)
        verify(guard).releaseActiveSession(3L)
    }

    @Test
    fun `finishing once the clock has run out closes the session for everybody`() {
        stored = stored.copy(deadlineAt = Instant.now().minusSeconds(30))
        given(attemptRepository.findByPlayerIdOrderByOrdinalAsc(nn(any(Long::class.java)))).willReturn(emptyList())

        val dto = service.finish(you, "t1")

        assertThat(dto.status).isEqualTo(PuzzleSessionStatus.FINISHED)
        verify(settlementService).settle("t1")
    }

    @Test
    fun `only a tournament can be finished early`() {
        stored = PuzzleSession(id = "t1", mode = PuzzleMode.RACE, status = PuzzleSessionStatus.RUNNING, seats = 3)

        assertThatThrownBy { service.finish(you, "t1") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Only a tournament")
    }

    @Test
    fun `a session that is over cannot be finished by a player still in it`() {
        stored = stored.copy(status = PuzzleSessionStatus.ABANDONED)

        assertThatThrownBy { service.finish(you, "t1") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("not running")
    }

    @Test
    fun `somebody outside the field cannot finish it`() {
        assertThatThrownBy { service.finish(user(99L), "t1") }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Not a participant")
    }

    private fun user(id: Long) =
        User(
            id = id,
            email = "p$id@example.com",
            nickname = "player$id",
            roles = listOf(UserRole.USER),
        )

    // Launders a Mockito matcher (platform null) into a non-null type so the
    // Kotlin compiler does not insert a null check at the mocked call site.
    private fun <T> any(type: Class<T>): T? = org.mockito.ArgumentMatchers.any(type)

    private fun <T> any(): T? = org.mockito.ArgumentMatchers.any()

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
