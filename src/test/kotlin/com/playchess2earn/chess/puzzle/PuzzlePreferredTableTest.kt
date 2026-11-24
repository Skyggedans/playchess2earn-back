package com.playchess2earn.chess.puzzle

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
import org.redisson.api.RLock
import org.redisson.api.RedissonClient
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import org.springframework.data.redis.core.ZSetOperations.TypedTuple
import org.springframework.web.server.ResponseStatusException
import java.math.BigDecimal
import java.util.Optional

/**
 * `Join · N` on a live card seats the player at that card's table.
 *
 * Until now the tap only carried the seat's stake, and the pairing then chose
 * the nearest-rated table in the band. With one table per stake those are the
 * same table, which is why nobody noticed; with two, the player is escrowed at
 * a table they never looked at.
 *
 * The queue service here is the real one over a mocked Redis, because the whole
 * point is which table the pairing hands back — a mocked queue could only assert
 * that an argument was passed.
 */
class PuzzlePreferredTableTest {
    private val sessionRepository = mock(PuzzleSessionRepository::class.java)
    private val playerRepository = mock(PuzzleSessionPlayerRepository::class.java)
    private val attemptRepository = mock(PuzzleAttemptRepository::class.java)
    private val selector = mock(PuzzleSelector::class.java)
    private val ratingService = mock(PuzzleRatingService::class.java)
    private val broadcaster = mock(PuzzleBroadcaster::class.java)
    private val guard = mock(PuzzleGuard::class.java)
    private val moneyService = mock(MoneyService::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val zSetOperations = mock(ZSetOperations::class.java) as ZSetOperations<String, Any>
    private val redissonClient = mock(RedissonClient::class.java)
    private val lock = mock(RLock::class.java)

    private val properties = PuzzleProperties(paidModesEnabled = true)

    private val service =
        PuzzleService(
            sessionRepository = sessionRepository,
            playerRepository = playerRepository,
            attemptRepository = attemptRepository,
            selector = selector,
            validator = PuzzleValidator(),
            ratingService = ratingService,
            statsService = mock(PuzzleStatsService::class.java),
            settlementService = mock(PuzzleSettlementService::class.java),
            queueService = PuzzleQueueService(redisTemplate, redissonClient),
            broadcaster = broadcaster,
            guard = guard,
            moneyService = moneyService,
            responsibleGuard = mock(ResponsibleGuard::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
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

    private val terms = properties.modeOrNull(PuzzleMode.RACE)!!
    private val stake = terms.stakes.first()

    @BeforeEach
    fun setUp() {
        given(redisTemplate.opsForZSet()).willReturn(zSetOperations)
        given(redissonClient.getLock(nn(ArgumentMatchers.anyString()))).willReturn(lock)
        given(lock.tryLock(ArgumentMatchers.anyLong(), ArgumentMatchers.anyLong(), nn(ArgumentMatchers.any())))
            .willReturn(true)
        given(lock.isHeldByCurrentThread).willReturn(true)

        given(moneyService.hasMoneyOnBalance(nn(ArgumentMatchers.any(User::class.java)), nn(ArgumentMatchers.any())))
            .willReturn(true)
        given(sessionRepository.save(nn(ArgumentMatchers.any(PuzzleSession::class.java))))
            .willAnswer { it.arguments[0] }
        given(playerRepository.save(nn(ArgumentMatchers.any(PuzzleSessionPlayer::class.java))))
            .willAnswer { it.arguments[0] }
        given(playerRepository.findBySessionId(nn(ArgumentMatchers.anyString()))).willReturn(emptyList())
        given(ratingService.ratingOf(ArgumentMatchers.anyLong())).willReturn(1500)
    }

    @Test
    fun theTableTheCallerTappedIsTheOneTheyAreSeatedAt() {
        // Two tables open at the same stake, and the other one is the nearer
        // pairing. The tap must win: that is the card the player read.
        stubQueue("nearer" to 1520.0, "tapped" to 1650.0)
        stubTable("tapped")
        stubTable("nearer")

        val seated = service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RACE, stake, tableId = "tapped"))

        assertThat(seated.id).isEqualTo("tapped")
    }

    @Test
    fun aTappedTableThatHasGoneIsRefusedRatherThanReplacedWithAFreshOne() {
        // The silent fallback is the thing to avoid: it escrows the player at a
        // brand-new empty table while they believe they joined somebody.
        stubQueue()

        assertThatThrownBy { service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RACE, stake, "gone")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("That table is no longer open")

        verify(moneyService, never()).reserve(
            nn(ArgumentMatchers.any(User::class.java)),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
    }

    @Test
    fun aTappedTableOutsideTheRatingBandIsRefused() {
        // The strip never showed it; a stale client asking for it is told to
        // re-read rather than quietly seated somewhere else.
        stubQueue("tapped" to 2400.0)
        stubTable("tapped")

        assertThatThrownBy { service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RACE, stake, "tapped")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("That table is no longer open")
    }

    @Test
    fun aTappedTableTheCallerAlreadySitsAtIsRefused() {
        stubQueue("tapped" to 1500.0)
        stubTable("tapped")
        given(playerRepository.findBySessionIdAndUserId("tapped", 1L))
            .willReturn(PuzzleSessionPlayer(session = session("tapped"), user = user, seat = 0))

        assertThatThrownBy { service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RACE, stake, "tapped")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("That table is no longer open")
    }

    @Test
    fun aPlainPlayWithNoTableAskedForStillOpensOne() {
        // The refusal belongs to the tap, not to the queue: Play with an empty
        // strip must still open a table, as it always did.
        stubQueue()

        val opened = service.startSession(user, PuzzleSessionCreateDto(PuzzleMode.RACE, stake))

        assertThat(opened.status).isEqualTo(PuzzleSessionStatus.MATCHING)
        verify(moneyService).reserve(
            nn(ArgumentMatchers.any(User::class.java)),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
    }

    private fun stubTable(sessionId: String) {
        given(sessionRepository.findById(sessionId)).willReturn(Optional.of(session(sessionId)))
    }

    private fun session(sessionId: String) =
        PuzzleSession(
            id = sessionId,
            mode = PuzzleMode.RACE,
            status = PuzzleSessionStatus.MATCHING,
            stake = stake,
            seats = terms.seats,
        )

    private fun stubQueue(vararg tables: Pair<String, Double>) {
        given(
            zSetOperations.rangeWithScores(
                nn(ArgumentMatchers.anyString()),
                ArgumentMatchers.anyLong(),
                ArgumentMatchers.anyLong(),
            ),
        ).willReturn(
            tables
                .map { (id, score) -> TypedTuple.of(id as Any, score) }
                .toCollection(LinkedHashSet()),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
