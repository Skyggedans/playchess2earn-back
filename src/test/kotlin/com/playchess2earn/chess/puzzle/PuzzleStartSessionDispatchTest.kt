package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionCreateDto
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.web.server.ResponseStatusException

/**
 * Which start path each mode takes.
 *
 * This exists because the dispatch was missing entirely: `startMatched` was
 * written, wired to the queue and the broadcaster, covered by its own unit
 * tests — and never called. `startSession` fell straight through to the solo
 * branch, so duel, race and tournament each opened a one-player session that
 * would never fill, never count down and never find an opponent, while the
 * player's stake sat in escrow.
 *
 * Every other test passed. Nothing asserted the branch was reachable, so the
 * whole matchmaking feature was dead in a way only a human clicking the button
 * would notice.
 *
 * The assertion is deliberately behavioural rather than a `verify` on the queue:
 * an unstubbed [PuzzleQueueService.withOpenTable] returns null (no seat), which
 * a matched mode must turn into a refusal. A solo mode reaching that same code
 * would be the bug, and it cannot fake this outcome.
 */
class PuzzleStartSessionDispatchTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val selector = mock(PuzzleSelector::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val statsService = mock(PuzzleStatsService::class.java)
    private val settlementService = mock(PuzzleSettlementService::class.java)
    private val queueService = mock(PuzzleQueueService::class.java)
    private val broadcaster = mock(PuzzleBroadcaster::class.java)
    private val guard = mock(PuzzleGuard::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    private val properties = PuzzleProperties(paidModesEnabled = true)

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
            queueService = queueService,
            broadcaster = broadcaster,
            guard = guard,
            moneyService = moneyService,
            responsibleGuard = mock(ResponsibleGuard::class.java),
            accountLockProvider = accountLockProvider,
            mapper = PuzzleMapper(properties, mock(PuzzleRatingService::class.java)),
            properties = properties,
            moneyProperties = MoneyProperties(enforce = true),
            transformPicker = PuzzleTransformPicker(java.util.Random(1)),
            consentService = consentingPlayers(),
        )

    private val user =
        User(
            id = 1L,
            email = "p@example.com",
            nickname = "player",
            roles = listOf(UserRole.USER),
        )

    @BeforeEach
    fun setUp() {
        given(moneyService.hasMoneyOnBalance(nn(ArgumentMatchers.any(User::class.java)), nn(ArgumentMatchers.any())))
            .willReturn(true)
        given(sessionRepository.save(nn(ArgumentMatchers.any(PuzzleSession::class.java))))
            .willAnswer { it.arguments[0] }
        given(playerRepository.save(nn(ArgumentMatchers.any(PuzzleSessionPlayer::class.java))))
            .willAnswer { it.arguments[0] }
        given(attemptRepository.save(nn(ArgumentMatchers.any(PuzzleAttempt::class.java))))
            .willAnswer { it.arguments[0] }
        given(playerRepository.findBySessionId(nn(ArgumentMatchers.anyString()))).willReturn(emptyList())
        given(selector.pick(ArgumentMatchers.anyLong(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()))
            .willReturn(listOf(puzzle()))
    }

    @Test
    fun everyMatchedModeIsSeatedThroughTheQueue() {
        listOf(PuzzleMode.DUEL, PuzzleMode.RACE, PuzzleMode.TOURNAMENT).forEach { mode ->
            val stake = properties.modeOrNull(mode)!!.stakes.first()

            assertThatThrownBy { service.startSession(user, PuzzleSessionCreateDto(mode, stake)) }
                .describedAs("$mode must go through matchmaking, not open a solo session")
                .isInstanceOf(ResponseStatusException::class.java)
                .hasMessageContaining("Matchmaking")
        }
    }

    @Test
    fun aSoloModeOpensItsSessionWithoutTheQueue() {
        val stake = properties.modeOrNull(PuzzleMode.RUSH)!!.stakes.first()

        val session = service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RUSH, stake))

        assertThat(session.mode).isEqualTo(PuzzleMode.RUSH)
        assertThat(session.status).isEqualTo(PuzzleSessionStatus.RUNNING)
    }

    @Test
    fun aMatchedModeTakesNoStakeWhenItCannotBeSeated() {
        // The refusal must come before the money moves. Escrowing first and
        // failing after would leave a stake against a session that never opened.
        val stake = properties.modeOrNull(PuzzleMode.DUEL)!!.stakes.first()

        runCatching { service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.DUEL, stake)) }

        org.mockito.Mockito.verify(moneyService, org.mockito.Mockito.never()).reserve(
            nn(ArgumentMatchers.any(User::class.java)),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
    }

    private fun puzzle() =
        Puzzle(
            id = 7L,
            lichessId = "seed0001",
            fen = "6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1",
            solutionUci = "a1a8",
            plyCount = 1,
            rating = 1200,
            ratingDev = 100,
            sortKey = 0.5,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
