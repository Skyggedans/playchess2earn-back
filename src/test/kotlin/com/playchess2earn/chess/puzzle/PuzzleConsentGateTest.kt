package com.playchess2earn.chess.puzzle

import com.playchess2earn.chess.fairplay.FairPlayConsentService
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.puzzle.dto.PuzzleSessionCreateDto
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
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
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

/**
 * Paid modes open only behind the current proctoring consent (EG-825): no
 * consent, no paid session and no queue seat — refused before a cent moves —
 * while the free daily puzzle stays open to everybody.
 */
class PuzzleConsentGateTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val selector = mock(PuzzleSelector::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val queueService = mock(PuzzleQueueService::class.java)
    private val consentService = mock(FairPlayConsentService::class.java)
    private val properties = PuzzleProperties(paidModesEnabled = true)

    private val service =
        PuzzleService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            attemptRepository = attemptRepository,
            selector = selector,
            validator = PuzzleValidator(),
            ratingService = mock(PuzzleRatingService::class.java),
            statsService = mock(PuzzleStatsService::class.java),
            settlementService = mock(PuzzleSettlementService::class.java),
            queueService = queueService,
            broadcaster = mock(PuzzleBroadcaster::class.java),
            guard = mock(PuzzleGuard::class.java),
            moneyService = moneyService,
            responsibleGuard = mock(ResponsibleGuard::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            mapper = PuzzleMapper(properties, mock(PuzzleRatingService::class.java)),
            properties = properties,
            moneyProperties = MoneyProperties(enforce = true),
            transformPicker = PuzzleTransformPicker(java.util.Random(1)),
            consentService = consentService,
        )

    private val user = User(id = 1L, email = "p@example.com", nickname = "player", roles = listOf(UserRole.USER))

    @BeforeEach
    fun setUp() {
        given(moneyService.hasMoneyOnBalance(nn(ArgumentMatchers.any(User::class.java)), nn(ArgumentMatchers.any())))
            .willReturn(true)
        given(sessionRepository.save(nn(ArgumentMatchers.any(PuzzleSession::class.java)))).willAnswer { it.arguments[0] }
        given(playerRepository.save(nn(ArgumentMatchers.any(PuzzleSessionPlayer::class.java)))).willAnswer { it.arguments[0] }
        given(attemptRepository.save(nn(ArgumentMatchers.any(PuzzleAttempt::class.java)))).willAnswer { it.arguments[0] }
        given(selector.pick(ArgumentMatchers.anyLong(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyInt()))
            .willReturn(listOf(puzzle()))
    }

    @Test
    fun `a paid session without the current proctoring consent is refused before any money moves`() {
        given(consentService.hasProctoringConsent(1L)).willReturn(false)

        listOf(PuzzleMode.RUSH, PuzzleMode.DUEL, PuzzleMode.RACE, PuzzleMode.TOURNAMENT).forEach { mode ->
            val stake = properties.modeOrNull(mode)!!.stakes.first()

            assertThatThrownBy { service.startSession(user, PuzzleSessionCreateDto(mode, stake)) }
                .`as`("%s", mode)
                .isInstanceOfSatisfying(ResponseStatusException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
                    assertThat(it.reason).isEqualTo("Fair-play consent required")
                }
        }

        verify(moneyService, never()).reserve(
            nn(ArgumentMatchers.any(User::class.java)),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
        org.mockito.Mockito.verifyNoInteractions(queueService)
    }

    @Test
    fun `a paid session with the current proctoring consent opens`() {
        given(consentService.hasProctoringConsent(1L)).willReturn(true)

        val stake = properties.modeOrNull(PuzzleMode.RUSH)!!.stakes.first()

        assertThat(service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RUSH, stake)).status)
            .isEqualTo(PuzzleSessionStatus.RUNNING)
    }

    @Test
    fun `the free daily puzzle needs no consent`() {
        given(consentService.hasProctoringConsent(1L)).willReturn(false)

        assertThat(service.startFree(user).mode).isEqualTo(PuzzleMode.FREE)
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
