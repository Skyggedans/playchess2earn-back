package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.lobby.dto.MatchmakingPhase
import com.playchess2earn.chess.lobby.dto.MatchmakingSearchDto
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.event.StompSendToUserEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.web.BrokerDown
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapper
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.dto.UserDto
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willAnswer
import org.mockito.BDDMockito.willDoNothing
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.redisson.api.RLock
import org.redisson.api.RedissonClient
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.util.Date
import java.util.Optional

/**
 * The pre-game protocol: who gets paired with whom, who is told what, and what
 * each side is allowed to do to an offer.
 *
 * Runs against the real queue and store over an in-memory Redis ([FakeRedis]),
 * because "two seekers meet" is the behaviour under test — stubbing the store
 * would leave the test asserting its own arrangement. Only the settlement (the
 * transactional, money-moving half) is mocked; it has its own test.
 */
class MatchmakingServiceTest {
    private val redis = FakeRedis()
    private val redissonClient = mock(RedissonClient::class.java)
    private val lock = mock(RLock::class.java)

    private val queue = MatchmakingQueueService(redis.template, redissonClient)
    private val store = MatchmakingStore(redis.template)
    private val settlement = mock(MatchmakingSettlement::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val userRatingRepository = mock(UserRatingRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val userMapper = mock(UserMapper::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)
    private val responsibleGuard = mock(ResponsibleGuard::class.java)
    private val fullSeats = mock(FullSeatGuard::class.java)

    private val properties =
        MatchmakingProperties(
            ratingBand = 200,
            proposalTimeout = Duration.ofSeconds(8),
            declineCooldown = Duration.ofSeconds(60),
            seekTtl = Duration.ofMinutes(10),
        )

    private val service =
        MatchmakingService(
            queue = queue,
            store = store,
            settlement = settlement,
            moneyService = moneyService,
            moneyProperties = MoneyProperties(enforce = true, settlementRake = BigDecimal("0.05")),
            properties = properties,
            userRatingRepository = userRatingRepository,
            userRepository = userRepository,
            userMapper = userMapper,
            accountLockProvider = accountLockProvider,
            // Off here: this suite is about pairing, and every fixture below
            // stakes money without asking for a camera. RecordingPolicyTest and
            // MatchmakingRecordingTest cover the rule itself.
            recordingPolicy = RecordingPolicy(RecordingProperties(enforceForStakes = false), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = responsibleGuard,
            fullSeats = fullSeats,
            antiCheat = AntiCheatProperties(),
            eventPublisher = eventPublisher,
            redissonClient = redissonClient,
        )

    private val alice = user(1L, "winged004")
    private val bob = user(2L, "qwerty56")

    @BeforeEach
    fun setUp() {
        given(redissonClient.getLock(nn(ArgumentMatchers.anyString()))).willReturn(lock)
        given(lock.tryLock(ArgumentMatchers.anyLong(), ArgumentMatchers.anyLong(), nn(ArgumentMatchers.any())))
            .willReturn(true)
        given(lock.isHeldByCurrentThread).willReturn(true)

        given(moneyService.hasMoneyOnBalance(nn(ArgumentMatchers.any()), nn(ArgumentMatchers.any()))).willReturn(true)

        listOf(alice, bob).forEach { user ->
            given(userRepository.findById(user.id!!)).willReturn(Optional.of(user))
            given(userMapper.mapToDto(user)).willReturn(
                UserDto(id = user.id, email = user.email, nickname = user.nickname, roles = user.roles),
            )
        }
    }

    // ---------- searching ----------

    @Test
    fun `a service account never enters the queue`() {
        // The deploy canary's players are hidden from every public list; a
        // pairing with a real player would be a game that player cannot find.
        val canary = User(id = 9L, email = "canary-white@pc2e.local", nickname = "canary-white", roles = listOf(UserRole.USER, UserRole.SERVICE))

        assertThatThrownBy { service.startSearch(canary, search(bet = BigDecimal.ZERO)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Service accounts play only each other")

        assertThat(store.seekOfUser(9L)).isNull()
    }

    @Test
    fun `an empty pool leaves the seeker searching and moves no money`() {
        val state = service.startSearch(alice, search())

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        assertThat(state.pool?.searching).isEqualTo(1)

        // The mockup's searching screen says nothing about escrow because there
        // is none: a queue slot must not hold a player's balance hostage.
        verify(moneyService, never()).reserve(
            nn(ArgumentMatchers.any()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
    }

    @Test
    fun `the second seeker in a pool is paired with the first`() {
        service.startSearch(alice, search())

        val state = service.startSearch(bob, search())

        assertThat(state.phase).isEqualTo(MatchmakingPhase.PROPOSED)
        assertThat(state.pairing?.opponent?.nickname).isEqualTo("winged004")
        assertThat(state.pairing?.youAccepted).isFalse()
        assertThat(state.pairing?.opponentAccepted).isFalse()

        // Both sides must learn about the offer; only the arrival got a response.
        assertThat(pushedUsers()).contains("1", "2")
    }

    @Test
    fun `the winner's quoted payout is the pot less the rake, not the doubled stake`() {
        service.startSearch(alice, search())

        val state = service.startSearch(bob, search())

        // 10 staked each, 5% rake on the stake: 20 - 0.50.
        assertThat(state.pairing?.payout).isEqualByComparingTo(BigDecimal("19.50"))
    }

    @Test
    fun `a seeker is never paired with themselves`() {
        service.startSearch(alice, search())

        // A second request from the same player — a double click, a reload — must
        // return the existing search rather than pair them with their own seek.
        val state = service.startSearch(alice, search())

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `players wanting different terms do not meet`() {
        service.startSearch(alice, search(bet = BigDecimal.TEN))

        val state = service.startSearch(bob, search(bet = BigDecimal("25")))

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `players too far apart in rating do not meet`() {
        givenRating(alice, 1200)
        givenRating(bob, 1900)

        service.startSearch(alice, search())

        assertThat(service.startSearch(bob, search()).phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `cancelling a search empties the pool`() {
        service.startSearch(alice, search())

        assertThat(service.cancelSearch(alice).phase).isEqualTo(MatchmakingPhase.IDLE)
        assertThat(service.startSearch(bob, search()).phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `cancelling out of an offer really leaves the pool`() {
        givenUnwindRequeues()
        service.startSearch(alice, search())
        service.startSearch(bob, search())

        assertThat(service.cancelSearch(alice).phase).isEqualTo(MatchmakingPhase.IDLE)

        // Cancel used to return through decline, which re-queues BOTH players —
        // so the one who walked away stayed in the pool, was offered another
        // game on a screen they had left, and was re-queued again when it
        // expired. A permanent ghost.
        assertThat(service.currentState(alice).phase).isEqualTo(MatchmakingPhase.IDLE)
    }

    @Test
    fun `the opponent of a cancelled offer keeps searching`() {
        givenUnwindRequeues()
        service.startSearch(alice, search())
        service.startSearch(bob, search())

        service.cancelSearch(alice)

        // Bob said nothing and wants a game — unwinding the offer is right for
        // him, it is only the canceller who has to come back out.
        assertThat(service.currentState(bob).phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `the offer states how wide its window is`() {
        service.startSearch(alice, search())

        val state = service.startSearch(bob, search())

        // The client draws a bar that empties over this; it used to hard-code 8.
        assertThat(state.pairing?.windowSeconds).isEqualTo(properties.proposalTimeout.seconds)
    }

    @Test
    fun `a reloaded client rejoins the search it left behind`() {
        service.startSearch(alice, search())

        assertThat(service.currentState(alice).phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `a locked account cannot enter matchmaking`() {
        given(accountLockProvider.lockFor(1L)).willReturn(
            AccountLockSnapshot(reason = "Tribunal", caseId = 1L, lockedAt = Date(), lockedUntil = null),
        )

        assertThatThrownBy { service.startSearch(alice, search()) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.LOCKED)
    }

    @Test
    fun `a seeker who cannot cover the stake is turned away before joining the queue`() {
        given(moneyService.hasMoneyOnBalance(nn(ArgumentMatchers.any()), nn(ArgumentMatchers.any()))).willReturn(false)

        assertThatThrownBy { service.startSearch(alice, search()) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Not enough money")
    }

    // ---------- the player's own limits ----------

    @Test
    fun `a stake over the player's own cap never joins the queue`() {
        willThrow(CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.RG_STAKE_LIMIT, "nope"))
            .given(responsibleGuard)
            .requireStakeAllowed(nn(ArgumentMatchers.anyLong()), nn(ArgumentMatchers.any()))

        assertThrows(CodedApiException::class.java) { service.startSearch(alice, search()) }

        verify(moneyService, never()).reserve(
            nn(ArgumentMatchers.any()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.anyString()),
            nn(ArgumentMatchers.any()),
        )
    }

    @Test
    fun `a paired player may still accept after a break begins`() {
        val pairingId = pairUp()

        // The stake cleared when the search started. A break that begins in the
        // seconds before confirmation must not strand two players with their
        // money already reserved — the same stance GeoGuard.currentDecision
        // takes, and for the same reason.
        willThrow(CodedApiException(HttpStatus.LOCKED, ApiErrorCode.RG_TIMEOUT_ACTIVE, "paused"))
            .given(responsibleGuard)
            .requireStakeAllowed(nn(ArgumentMatchers.anyLong()), nn(ArgumentMatchers.any()))

        val state = service.accept(alice, pairingId)

        assertThat(state.phase).isEqualTo(MatchmakingPhase.AWAITING_OPPONENT)
        verify(moneyService).reserve(alice, MoneyService.REF_MATCHMAKING, pairingId, BigDecimal.TEN)
    }

    // ---------- one Full seat (GR-PRES-18, EG-639) ----------
    //
    // A Full search is a Full seat. It is asked of the guard before any lock,
    // then again under the player's own claim; the race itself, on Postgres,
    // is LobbyFullTableRaceTest.

    @Test
    fun `a Full search by a player who holds a Full seat is refused before they join the queue`() {
        willThrow(held()).given(fullSeats).requireNoneHeld(1L)

        assertFullTableHeld { service.startSearch(alice, search(recordable = true)) }

        assertThat(store.seekOfUser(1L)).isNull()
        verify(fullSeats, never()).claim(1L)
    }

    @Test
    fun `a Full seat taken while the seeker waited for the claim refuses the search before the money check`() {
        willDoNothing().willThrow(held()).given(fullSeats).requireNoneHeld(1L)

        assertFullTableHeld { service.startSearch(alice, search(recordable = true)) }

        val order = inOrder(fullSeats)

        order.verify(fullSeats).requireNoneHeld(1L)
        order.verify(fullSeats).claim(1L)
        order.verify(fullSeats).requireNoneHeld(1L)
        assertThat(store.seekOfUser(1L)).isNull()
        verify(moneyService, never()).hasMoneyOnBalance(nn(ArgumentMatchers.any()), nn(ArgumentMatchers.any()))
    }

    @Test
    fun `a second identical Full search returns the search already running`() {
        givenTheGuardCountsFullSearches()

        val first = service.startSearch(alice, search(recordable = true))
        val second = service.startSearch(alice, search(recordable = true))

        // A double click on "Find an opponent": the search it started, never
        // FULL_TABLE_HELD for the seat that search itself is.
        assertThat(second.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        assertThat(second.criteria).isEqualTo(first.criteria)
        verify(fullSeats, times(1)).claim(1L)
    }

    @Test
    fun `a double click that waited on the claim gets back the search its twin started`() {
        givenTheGuardCountsFullSearches()

        val twin = seek("twin", 1L, GameSideSelection.RANDOM, recordable = true)

        // The twin held the claim, queued and committed while this one waited.
        willAnswer { store.saveSeek(twin, properties.seekTtl) }.given(fullSeats).claim(1L)

        val state = service.startSearch(alice, search(recordable = true))

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        assertThat(store.seekOfUser(1L)?.id).isEqualTo("twin")
        verify(fullSeats, times(1)).requireNoneHeld(1L)
    }

    @Test
    fun `a double click whose twin queued just before its own check gets that search back`() {
        val twin = seek("twin", 1L, GameSideSelection.RANDOM, recordable = true)

        // The twin's seek landed between this request's first look at the
        // player's state and the guard's: the Full seat the guard finds is the
        // twin's search.
        willAnswer {
            store.saveSeek(twin, properties.seekTtl)

            throw held()
        }.given(fullSeats).requireNoneHeld(1L)

        val state = service.startSearch(alice, search(recordable = true))

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        assertThat(store.seekOfUser(1L)?.id).isEqualTo("twin")
        verify(fullSeats, never()).claim(1L)
    }

    @Test
    fun `an Off search never asks the Full-seat guard`() {
        service.startSearch(alice, search())
        service.startSearch(bob, search())

        verifyNoInteractions(fullSeats)
    }

    // ---------- Full meets only Full ----------

    @Test
    fun `a Full seeker never meets an Off one`() {
        service.startSearch(alice, search(recordable = true))

        val state = service.startSearch(bob, search())

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        assertThat(service.currentState(alice).phase).isEqualTo(MatchmakingPhase.SEARCHING)
    }

    @Test
    fun `a seeker who can share a screen meets a Full seeker who cannot`() {
        // A phone's Full search must still meet a desktop's: the declaration
        // decides what each seat is held to, not who may play whom.
        service.startSearch(alice, search(recordable = true, screenCapable = true))

        val state = service.startSearch(bob, search(recordable = true, screenCapable = false))

        assertThat(state.phase).isEqualTo(MatchmakingPhase.PROPOSED)
        assertThat(state.criteria?.screenCapable).isFalse()
        assertThat(store.pairingOfUser(1L)?.seekOf(1L)?.criteria?.screenCapable).isTrue()
    }

    @Test
    fun `the search echoes the declaration it was made with`() {
        val state = service.startSearch(alice, search(recordable = true, screenCapable = true))

        assertThat(state.criteria?.screenCapable).isTrue()
        assertThat(store.seekOfUser(1L)?.criteria?.screenCapable).isTrue()
    }

    @Test
    fun `a search that declared nothing stays undeclared`() {
        val state = service.startSearch(alice, search(recordable = true))

        assertThat(state.criteria?.screenCapable).isNull()
        assertThat(store.seekOfUser(1L)?.criteria?.screenCapable).isNull()
    }

    // ---------- confirming ----------

    @Test
    fun `accepting escrows the stake against the pairing and waits for the opponent`() {
        val pairingId = pairUp()

        val state = service.accept(alice, pairingId)

        assertThat(state.phase).isEqualTo(MatchmakingPhase.AWAITING_OPPONENT)
        assertThat(state.pairing?.youAccepted).isTrue()
        assertThat(state.pairing?.opponentAccepted).isFalse()

        // Held against the pairing, not a lobby game — there is no game yet.
        verify(moneyService).reserve(alice, MoneyService.REF_MATCHMAKING, pairingId, BigDecimal.TEN)
        verify(settlement, never()).start(nn(ArgumentMatchers.any()))
    }

    @Test
    fun `the second confirmation starts the game and tells both players where it is`() {
        val pairingId = pairUp()

        given(settlement.start(nn(ArgumentMatchers.any()))).willReturn("g4me")

        service.accept(alice, pairingId)

        val state = service.accept(bob, pairingId)

        assertThat(state.phase).isEqualTo(MatchmakingPhase.MATCHED)
        assertThat(state.gameId).isEqualTo("g4me")

        val matched = pushedStates().filter { it.phase == MatchmakingPhase.MATCHED }

        assertThat(matched).hasSize(2)
        assertThat(matched.map { it.gameId }).containsOnly("g4me")
    }

    @Test
    fun `confirming twice neither double-charges nor starts the game`() {
        val pairingId = pairUp()

        service.accept(alice, pairingId)

        val state = service.accept(alice, pairingId)

        assertThat(state.phase).isEqualTo(MatchmakingPhase.AWAITING_OPPONENT)
        verify(moneyService).reserve(alice, MoneyService.REF_MATCHMAKING, pairingId, BigDecimal.TEN)
        verify(settlement, never()).start(nn(ArgumentMatchers.any()))
    }

    @Test
    fun `a stranger cannot confirm somebody else's offer`() {
        val pairingId = pairUp()
        val carol = user(3L, "intruder")

        assertThatThrownBy { service.accept(carol, pairingId) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.FORBIDDEN)
    }

    @Test
    fun `an offer that has already run out cannot be confirmed`() {
        val pairingId = pairUp()

        expire(pairingId)

        assertThatThrownBy { service.accept(alice, pairingId) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.GONE)
    }

    // ---------- declining and expiry ----------

    @Test
    fun `declining unwinds the offer and puts the decliner back to searching`() {
        val pairingId = pairUp()

        givenUnwindRequeues()

        val state = service.decline(alice, pairingId)

        assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
        verify(settlement).unwind(nn(ArgumentMatchers.any()))
    }

    @Test
    fun `both sides are told to go back to searching, not just the decliner`() {
        val pairingId = pairUp()

        givenUnwindRequeues()

        service.decline(alice, pairingId)

        val searching = pushedStates().filter { it.phase == MatchmakingPhase.SEARCHING }

        assertThat(searching).hasSize(2)
    }

    @Test
    fun `an offer nobody confirmed is unwound by the sweep`() {
        val pairingId = pairUp()

        expire(pairingId)

        service.expireStalePairings()

        verify(settlement).unwind(nn(ArgumentMatchers.any()))
    }

    @Test
    fun `the sweep leaves an offer that still has time on it alone`() {
        pairUp()

        service.expireStalePairings()

        verify(settlement, never()).unwind(nn(ArgumentMatchers.any()))
    }

    // ---------- seating ----------

    @Test
    fun `the only player who asked for a colour gets it`() {
        val wantsWhite = seek("a", 1L, GameSideSelection.WHITE)
        val doesNotCare = seek("b", 2L, GameSideSelection.RANDOM)

        assertThat(service.assignSides(doesNotCare, wantsWhite).first).isEqualTo(wantsWhite)
        assertThat(service.assignSides(wantsWhite, doesNotCare).first).isEqualTo(wantsWhite)
    }

    @Test
    fun `asking for black seats the other player as white`() {
        val wantsBlack = seek("a", 1L, GameSideSelection.BLACK)
        val doesNotCare = seek("b", 2L, GameSideSelection.RANDOM)

        assertThat(service.assignSides(wantsBlack, doesNotCare).first).isEqualTo(doesNotCare)
    }

    @Test
    fun `when both want the same colour the seating is decided the same way on every node`() {
        // Both asked for White, so somebody has to be disappointed — but two nodes
        // resolving the same pairing must never disagree about who.
        val one = seek("aaa", 1L, GameSideSelection.WHITE)
        val two = seek("bbb", 2L, GameSideSelection.WHITE)

        assertThat(service.assignSides(one, two)).isEqualTo(service.assignSides(two, one))
    }

    // ---------- the broker is down (EG-509) ----------
    //
    // While the relay has no broker it refuses every push. A pairing lives in
    // Redis and no transaction holds the push back, so it ran inside the
    // request: thrown, it answered 500 with the pairing already made, the
    // client was told the search failed, and the offer expired unseen. The
    // answer is the caller's own state; the other side re-reads theirs when
    // its socket comes back.

    @Test
    fun `a pairing made while the broker is down is answered with the offer, and both sides hold it`() =
        whileTheBrokerIsDown {
            service.startSearch(alice, search())

            val state = service.startSearch(bob, search())

            assertThat(state.phase).isEqualTo(MatchmakingPhase.PROPOSED)
            assertThat(store.pairingOfUser(alice.id!!)?.id).isEqualTo(state.pairing?.id)
            assertThat(store.pairingOfUser(bob.id!!)?.id).isEqualTo(state.pairing?.id)
            // What alice's client reads once it is connected again.
            assertThat(service.currentState(alice).pairing?.id).isEqualTo(state.pairing?.id)
        }

    @Test
    fun `both confirmations go through while the broker is down, and the second one starts the game`() =
        whileTheBrokerIsDown {
            val pairingId = pairUp()

            given(settlement.start(nn(ArgumentMatchers.any()))).willReturn("g4me")

            assertThat(service.accept(alice, pairingId).phase).isEqualTo(MatchmakingPhase.AWAITING_OPPONENT)

            val state = service.accept(bob, pairingId)

            assertThat(state.phase).isEqualTo(MatchmakingPhase.MATCHED)
            assertThat(state.gameId).isEqualTo("g4me")
        }

    @Test
    fun `a decline while the broker is down still puts both sides back to searching`() =
        whileTheBrokerIsDown {
            val pairingId = pairUp()

            givenUnwindRequeues()

            val state = service.decline(alice, pairingId)

            assertThat(state.phase).isEqualTo(MatchmakingPhase.SEARCHING)
            assertThat(store.pairingOfUser(bob.id!!)).isNull()
            assertThat(store.seekOfUser(bob.id!!)).isNotNull()
        }

    // ---------- helpers ----------

    /**
     * Runs [test] with the pushes going where the app sends them: published
     * outside a transaction, so the after-commit listener runs at once, into a
     * relay that has no broker. Every push it makes must reach that relay.
     */
    private fun whileTheBrokerIsDown(test: () -> Unit) {
        val broker = BrokerDown()
        val listener =
            AfterCommitListener(
                mock(EmailService::class.java),
                mock(LiveKitService::class.java),
                mock(RecordingService::class.java),
                broker.pushes,
            )

        willAnswer { listener.onStompSendToUser(it.getArgument(0)) }
            .given(eventPublisher)
            .publishEvent(nn(ArgumentMatchers.any(StompSendToUserEvent::class.java)))

        test()

        assertThat(broker.dropped()).`as`("pushes the relay refused").isEqualTo(pushedEvents().size.toDouble())
    }

    private fun pairUp(): String {
        service.startSearch(alice, search())

        return service.startSearch(bob, search()).pairing!!.id
    }

    /** Drags a live offer's deadline into the past, as the clock would. */
    private fun expire(pairingId: String) {
        val pairing = store.pairing(pairingId)!!

        store.savePairing(pairing.copy(expiresAtEpochMs = 0), Duration.ofMinutes(1))
    }

    /** Makes the mocked settlement do the one thing the protocol reads back. */
    private fun givenUnwindRequeues() {
        given(settlement.unwind(nn(ArgumentMatchers.any()))).willAnswer { invocation ->
            val pairing = invocation.getArgument<MatchmakingPairing>(0)

            store.deletePairing(pairing)
            listOf(pairing.white, pairing.black).forEach { store.saveSeek(it, properties.seekTtl) }

            null
        }
    }

    private fun givenRating(
        user: User,
        rating: Int,
    ) {
        given(
            userRatingRepository.findByUserIdAndVariantAndSpeed(
                user.id!!,
                GameVariant.CLASSIC,
                com.playchess2earn.chess.shared.chess.Speed.RAPID,
            ),
        ).willReturn(
            com.playchess2earn.chess.rating.UserRating(
                user = user,
                variant = GameVariant.CLASSIC,
                speed = com.playchess2earn.chess.shared.chess.Speed.RAPID,
                rating = rating.toDouble(),
            ),
        )
    }

    private fun pushedEvents(): List<StompSendToUserEvent> {
        val captor = ArgumentCaptor.forClass(Any::class.java)

        verify(eventPublisher, atLeastOnce()).publishEvent(nn(captor.capture()))

        return captor.allValues.filterIsInstance<StompSendToUserEvent>()
    }

    private fun pushedUsers() = pushedEvents().map { it.user }

    private fun pushedStates() = pushedEvents().mapNotNull { it.payload as? com.playchess2earn.chess.lobby.dto.MatchmakingStateDto }

    /**
     * The guard as it answers for real: alice's own Full search, or the offer
     * it turned into, is a Full seat.
     */
    private fun givenTheGuardCountsFullSearches() {
        willAnswer {
            val searching = store.seekOfUser(1L)?.criteria?.recordable == true
            val offered = store.pairingOfUser(1L)?.seekOf(1L)?.criteria?.recordable == true

            if (searching || offered) throw held()

            null
        }.given(fullSeats).requireNoneHeld(1L)
    }

    private fun held() =
        CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.FULL_TABLE_HELD, "You already have a Full table — finish or cancel it first")

    private fun assertFullTableHeld(call: () -> Unit) {
        assertThatThrownBy { call() }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.code).isEqualTo(ApiErrorCode.FULL_TABLE_HELD)
            }
    }

    private fun search(
        bet: BigDecimal = BigDecimal.TEN,
        recordable: Boolean = false,
        screenCapable: Boolean? = null,
    ) = MatchmakingSearchDto(
        bet = bet,
        time = 600_000,
        timeIncrement = 1_000,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = recordable,
        side = GameSideSelection.RANDOM,
        screenCapable = screenCapable,
    )

    private fun seek(
        id: String,
        userId: Long,
        side: GameSideSelection,
        recordable: Boolean = false,
    ) = MatchmakingSeek(
        id = id,
        userId = userId,
        rating = 1500,
        criteria =
            MatchmakingCriteria(
                variant = GameVariant.CLASSIC,
                timeLimit = GameTimeLimit.LIMITED,
                time = 600_000,
                timeIncrement = 1_000,
                bet = BigDecimal.TEN,
                recordable = recordable,
                side = side,
            ),
        queuedAtEpochMs = 0,
    )

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
