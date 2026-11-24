package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzleMoveDto
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.Optional

/**
 * The submit path — the one place a client can try to influence a money outcome,
 * so every guard on it gets a test.
 */
class PuzzleServiceMoveTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val selector = mock(PuzzleSelector::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val statsService = mock(PuzzleStatsService::class.java)
    private val settlementService = mock(PuzzleSettlementService::class.java)
    private val guard = mock(PuzzleGuard::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    private val properties = PuzzleProperties()
    private val mapper = PuzzleMapper(properties, mock(PuzzleRatingService::class.java))

    // Named rather than positional: this constructor grows with every mode, and
    // a silent reorder would be a test that passes while wiring the wrong thing.
    private val service =
        PuzzleService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            attemptRepository = attemptRepository,
            selector = selector,
            validator = PuzzleValidator(),
            ratingService = ratingService,
            statsService = statsService,
            settlementService = settlementService,
            queueService = mock(PuzzleQueueService::class.java),
            broadcaster = mock(PuzzleBroadcaster::class.java),
            guard = guard,
            moneyService = moneyService,
            responsibleGuard = mock(ResponsibleGuard::class.java),
            accountLockProvider = accountLockProvider,
            mapper = mapper,
            properties = properties,
            moneyProperties = MoneyProperties(enforce = true),
            transformPicker = PuzzleTransformPicker(java.util.Random(1)),
            consentService = consentingPlayers(),
        )

    private val user = user(1L)

    // Back-rank mate in one, unique key move.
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

    private lateinit var session: PuzzleSession
    private lateinit var player: PuzzleSessionPlayer
    private lateinit var attempt: PuzzleAttempt
    private lateinit var stored: PuzzleSession

    @BeforeEach
    fun setUp() {
        session =
            PuzzleSession(
                id = "s1",
                mode = PuzzleMode.FREE,
                status = PuzzleSessionStatus.RUNNING,
                startedAt = Instant.now(),
            )
        player = PuzzleSessionPlayer(id = 3L, session = session, user = user)
        attempt =
            PuzzleAttempt(
                id = 5L,
                player = player,
                puzzle = puzzle,
                user = user,
                ordinal = 0,
                servedAt = Instant.now(),
            )

        stored = session

        given(playerRepository.findBySessionIdAndUserId("s1", 1L)).willReturn(player)
        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0)).willReturn(attempt)
        given(playerRepository.findBySessionId("s1")).willAnswer { listOf(player) }
        given(attemptRepository.save(nn(any(PuzzleAttempt::class.java)))).willAnswer { it.arguments[0] }
        given(playerRepository.save(nn(any(PuzzleSessionPlayer::class.java)))).willAnswer { it.arguments[0] }

        // Model the repository rather than pinning a fixed row: the service
        // re-reads a session after settling it, exactly as JPA would inside the
        // transaction, and a frozen stub would hide that.
        given(sessionRepository.save(nn(any(PuzzleSession::class.java)))).willAnswer {
            stored = it.arguments[0] as PuzzleSession
            stored
        }
        given(sessionRepository.findById("s1")).willAnswer { Optional.of(stored) }
    }

    @Test
    fun scoresTheSolutionMoveAndClosesTheFreeSession() {
        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        assertThat(result.correct).isTrue()
        assertThat(result.solved).isTrue()
        assertThat(result.points).isEqualTo(properties.basePoints)
        assertThat(result.session?.status).isEqualTo(PuzzleSessionStatus.FINISHED)
    }

    @Test
    fun revealsTheThemeOnlyOnceThePuzzleIsOver() {
        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        // Withheld while solving — "backRank" names the move — and safe now.
        assertThat(result.theme).isEqualTo("backRank")
    }

    @Test
    fun letsAFreePlayerRetryAfterAWrongMove() {
        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "g1g2"))

        assertThat(result.correct).isFalse()
        assertThat(result.result).isEqualTo(PuzzleAttemptResult.PENDING)
        assertThat(result.session).isNull()

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository).save(nn(saved.capture()))
        assertThat(saved.value.wrongMoves).isEqualTo(1)
    }

    @Test
    fun endsTheAttemptOnAWrongMoveWhenTheSessionIsStaked() {
        // Single-strike scoring is also what stops a player brute-forcing every
        // legal move for the pot.
        stakedSession()

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "g1g2"))

        assertThat(result.result).isEqualTo(PuzzleAttemptResult.FAILED)
        assertThat(result.misses).isEqualTo(1)
    }

    @Test
    fun rejectsAResentMoveWhoseServerPlyHasAlreadyAdvanced() {
        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0)).willReturn(attempt.copy(ply = 2))

        assertThatThrownBy { service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Stale move")
    }

    @Test
    fun rejectsASecondSubmitOnAFinishedAttempt() {
        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0))
            .willReturn(attempt.copy(result = PuzzleAttemptResult.SOLVED))

        assertThatThrownBy { service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("already finished")

        verify(ratingService, never()).applyAttempt(
            nn(any(User::class.java)),
            nn(any(Puzzle::class.java)),
            nn(any(PuzzleAttempt::class.java)),
            nn(any(String::class.java)),
        )
    }

    @Test
    fun refusesAMoveFromSomebodyWhoIsNotAParticipant() {
        val intruder = user(99L)

        given(playerRepository.findBySessionIdAndUserId("s1", 99L)).willReturn(null)

        assertThatThrownBy { service.move(intruder, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Not a participant")
    }

    @Test
    fun refusesAMoveOnASessionThatIsNotRunning() {
        stored = session.copy(status = PuzzleSessionStatus.FINISHED)

        assertThatThrownBy { service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("not running")
    }

    @Test
    fun raisesRatherThanCountingAMissWhenTheSubmittedMoveIsIllegal() {
        // The board that rendered it already proved legality, so an illegal
        // submission means a tampered client, not a wrong answer.
        assertThatThrownBy { service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1b3")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("Illegal move")
    }

    @Test
    fun endsTheSessionWhenTheClockHasRunOutBeyondTheGracePeriod() {
        stored = session.copy(
            status = PuzzleSessionStatus.RUNNING,
            deadlineAt = Instant.now().minusSeconds(30),
        )
        given(attemptRepository.findByPlayerIdOrderByOrdinalAsc(3L)).willReturn(listOf(attempt))

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        assertThat(result.result).isEqualTo(PuzzleAttemptResult.TIMED_OUT)
        assertThat(result.session?.status).isEqualTo(PuzzleSessionStatus.FINISHED)
    }

    @Test
    fun stillAcceptsAMoveThatArrivesInsideTheGracePeriod() {
        // Network jitter must not cost a player the puzzle they solved in time.
        stored = session.copy(
            status = PuzzleSessionStatus.RUNNING,
            deadlineAt = Instant.now().minusMillis(200),
        )

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        assertThat(result.correct).isTrue()
    }

    @Test
    fun aHintRevealsTheFromSquareAndNothingElse() {
        val hint = service.hint(user, "s1", ordinal = 0)

        assertThat(hint.fromSquare).isEqualTo("a1")
        assertThat(hint.pointsFactorBps).isEqualTo(properties.hintPointsFactor)
    }

    @Test
    fun aHintedSolveScoresLessButIsNotRefused() {
        service.hint(user, "s1", ordinal = 0)

        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0)).willReturn(attempt.copy(hintUsed = true))

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        assertThat(result.correct).isTrue()
        assertThat(result.points).isLessThan(properties.basePoints * 2)
    }

    @Test
    fun theCombosMultiplierIsCappedSoALongRunCannotRunAway() {
        stakedSession()
        given(playerRepository.findBySessionIdAndUserId("s1", 1L))
            .willReturn(player.copy(combo = 100))
        given(selector.pick(nn(any(Long::class.java)), nn(any(Int::class.java)), nn(any(Int::class.java))))
            .willReturn(emptyList())

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        assertThat(result.points)
            .isEqualTo(properties.basePoints * (1 + properties.maxComboBonus))
    }

    @Test
    fun `a staked attempt served mirrored is solved by the mirrored move and hinted from the mirrored square`() {
        stakedSession()
        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0))
            .willReturn(attempt.copy(transform = PuzzleTransform.MIRROR_FILES))
        given(selector.pick(nn(any(Long::class.java)), nn(any(Int::class.java)), nn(any(Int::class.java))))
            .willReturn(emptyList())

        assertThat(service.hint(user, "s1", ordinal = 0).fromSquare).isEqualTo("h1")

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "h1h8"))

        assertThat(result.correct).isTrue()
        assertThat(result.solved).isTrue()
    }

    @Test
    fun `a staked session serves its next puzzle disguised, under a transform kept on the attempt`() {
        stakedSession()
        given(selector.pick(nn(any(Long::class.java)), nn(any(Int::class.java)), nn(any(Int::class.java))))
            .willReturn(listOf(puzzle))

        val result = service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))

        val served = saved.allValues.single { it.ordinal == 1 }

        assertThat(served.transform).isNotEqualTo(PuzzleTransform.IDENTITY)
        assertThat(result.next?.fen).isEqualTo(served.transform.fen(puzzle.fen))
        assertThat(result.next?.fen).isNotEqualTo(puzzle.fen)
    }

    @Test
    fun `the free puzzle is played in the bank's own frame`() {
        given(selector.pick(nn(any(Long::class.java)), nn(any(Int::class.java)), nn(any(Int::class.java))))
            .willReturn(listOf(puzzle))

        val dto = service.startFree(user)

        assertThat(dto.current?.fen).isEqualTo(puzzle.fen)
    }

    @Test
    fun `a move's telemetry is kept on the attempt as evidence`() {
        stakedSession()
        given(selector.pick(nn(any(Long::class.java)), nn(any(Int::class.java)), nn(any(Int::class.java))))
            .willReturn(emptyList())

        service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8", telemetry = telemetry(blurCount = 2, hiddenMs = 3_100)))

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))

        val kept = saved.allValues.last { it.ordinal == 0 }

        assertThat(kept.telemetryMoves).isEqualTo(1)
        assertThat(kept.telemetryBlurCount).isEqualTo(2)
        assertThat(kept.telemetryHiddenMs).isEqualTo(3_100L)
        assertThat(kept.telemetryPointerEvents).isEqualTo(30)
        assertThat(kept.telemetryUnhoveredMoves).isEqualTo(1)
        assertThat(kept.telemetryInputKind).isEqualTo("tap")
        assertThat(kept.telemetryWebdriver).isTrue()
        assertThat(kept.telemetryPlatform).isEqualTo("ios")
    }

    @Test
    fun `telemetry from every move of a line adds up on its attempt`() {
        val line =
            Puzzle(
                id = 8L,
                lichessId = "seed0002",
                fen = "5rk1/5ppp/8/8/8/8/8/3QR1K1 w - - 0 1",
                solutionUci = "d1d8 f8d8 e1e8",
                plyCount = 3,
                rating = 1400,
                ratingDev = 100,
                sortKey = 0.4,
            )
        val before = attempt.copy(ply = 2, telemetryMoves = 1, telemetryBlurCount = 1, telemetryHiddenMs = 400L)

        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0)).willReturn(withPuzzle(before, line))

        service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 2, uci = "e1e8", telemetry = telemetry(blurCount = 3, hiddenMs = 600)))

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))

        val kept = saved.allValues.last { it.ordinal == 0 }

        assertThat(kept.telemetryMoves).isEqualTo(2)
        assertThat(kept.telemetryBlurCount).isEqualTo(4)
        assertThat(kept.telemetryHiddenMs).isEqualTo(1_000L)
    }

    @Test
    fun `a move without telemetry leaves the attempt's evidence empty`() {
        service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8"))

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))

        assertThat(saved.allValues.last().telemetryMoves).isNull()
        assertThat(saved.allValues.last().telemetryWebdriver).isNull()
    }

    @Test
    fun `a client stopwatch far from the server's is kept on the attempt as clock drift`() {
        given(attemptRepository.findByPlayerIdAndOrdinal(3L, 0))
            .willReturn(
                PuzzleAttempt(
                    id = 5L,
                    player = player,
                    puzzle = puzzle,
                    user = user,
                    ordinal = 0,
                    servedAt = Instant.now().minusSeconds(20),
                ),
            )

        service.move(user, "s1", PuzzleMoveDto(ordinal = 0, ply = 0, uci = "a1a8", clientElapsedMs = 2_000))

        val saved = ArgumentCaptor.forClass(PuzzleAttempt::class.java)

        verify(attemptRepository, org.mockito.Mockito.atLeastOnce()).save(nn(saved.capture()))

        assertThat(saved.allValues.last().clockDriftMs).isBetween(17_000L, 20_000L)
    }

    private fun telemetry(
        blurCount: Int,
        hiddenMs: Long,
    ) = com.playchess2earn.chess.puzzle.dto.PuzzleMoveTelemetryDto(
        blurCount = blurCount,
        hiddenMs = hiddenMs,
        pointerEvents = 30,
        hoveredBeforeMove = false,
        inputKind = "tap",
        webdriver = true,
        platform = "ios",
    )

    private fun withPuzzle(
        attempt: PuzzleAttempt,
        puzzle: Puzzle,
    ) = PuzzleAttempt(
        id = attempt.id,
        player = attempt.player,
        puzzle = puzzle,
        user = attempt.user,
        ordinal = attempt.ordinal,
        ply = attempt.ply,
        servedAt = attempt.servedAt,
        telemetryMoves = attempt.telemetryMoves,
        telemetryBlurCount = attempt.telemetryBlurCount,
        telemetryHiddenMs = attempt.telemetryHiddenMs,
    )

    private fun stakedSession() {
        stored =
            PuzzleSession(
                id = "s1",
                mode = PuzzleMode.RUSH,
                status = PuzzleSessionStatus.RUNNING,
                stake = java.math.BigDecimal("10"),
                startedAt = Instant.now(),
            )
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

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
