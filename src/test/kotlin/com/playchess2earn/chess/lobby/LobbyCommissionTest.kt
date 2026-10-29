package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyCommissionDto
import com.playchess2earn.chess.lobby.dto.LobbyFilterDto
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.LobbyGameOutbidEvent
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import com.playchess2earn.chess.user.dto.UserDto
import com.playchess2earn.chess.shared.geo.GeoGuard
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.HashOperations
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.util.Date

/**
 * `PUT /lobby/commission` is the money half of the lobby's priority auction: it
 * reserves the caller's balance and raises a game's bid. It used to look up the
 * game by id and never ask whose it was, so anyone could spend their own money
 * against a stranger's row — reordering a lobby they do not own, and booking the
 * reserve against a game whose cancellation would refund somebody else.
 */
class LobbyCommissionTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val lobbyMapper = mock(LobbyMapper::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    @Suppress("UNCHECKED_CAST")
    private val hashOps = mock(HashOperations::class.java) as HashOperations<String, Any, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = lobbyMapper,
            moneyService = moneyService,
            eventPublisher = ApplicationEventPublisher { published.add(it) },
            objectMapper = mock(ObjectMapper::class.java),
            redisTemplate = redisTemplate,
            userService = mock(UserService::class.java),
            userRepository = mock(UserRepository::class.java),
            accountLockProvider = accountLockProvider,
            recordingPolicy = RecordingPolicy(RecordingProperties(), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            limits = LobbyLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    /** Everything the service published, in order. */
    private val published = mutableListOf<Any>()

    private val owner = User(id = 7L, email = "owner@example.com", nickname = "owner", roles = listOf(UserRole.USER))
    private val stranger = User(id = 8L, email = "other@example.com", nickname = "stranger", roles = listOf(UserRole.USER))

    private fun lobbyGame(
        status: LobbyGameStatus = LobbyGameStatus.WAIT,
        commission: BigDecimal = BigDecimal("4"),
    ) = LobbyGame(
        id = "g1",
        bet = BigDecimal.TEN,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        status = status,
        creatorNickname = owner.nickname,
        commission = commission,
        type = GameType.PUBLIC,
        creator = owner,
    )

    /** Somebody else's waiting game, holding a bid of its own. */
    private fun otherGame(
        id: String,
        of: User,
        commission: String,
    ) = LobbyGame(
        id = id,
        bet = BigDecimal.TEN,
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = false,
        side = GameSideSelection.RANDOM,
        status = LobbyGameStatus.WAIT,
        creatorNickname = of.nickname,
        commission = BigDecimal(commission),
        type = GameType.PUBLIC,
        creator = of,
    )

    private fun dtoFor(game: LobbyGame) =
        LobbyGameDto(
            id = game.id,
            creator = UserDto(id = 7L, email = owner.email, nickname = owner.nickname, roles = listOf(UserRole.USER)),
            bet = game.bet,
            time = game.time,
            timeIncrement = game.timeIncrement,
            timeLimit = game.timeLimit,
            ratingRangeMin = game.ratingRangeMin,
            ratingRangeMax = game.ratingRangeMax,
            variant = game.variant,
            recordable = game.recordable,
            side = game.side,
            status = game.status,
            whitePlayer = null,
            blackPlayer = null,
            whitePlayerOnline = false,
            blackPlayerOnline = false,
            creatorOnline = true,
            creatorNickname = game.creatorNickname,
            commission = game.commission,
            type = game.type,
            createdAt = Date(),
        )

    private fun givenBoostable(game: LobbyGame) {
        given(accountLockProvider.lockFor(anyLong())).willReturn(null)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(game)
        given(moneyService.hasMoneyOnBalance(anyUser(), anyAmount())).willReturn(true)
        given(lobbyRepository.saveAndFlush(anyLobbyGame())).willAnswer { it.arguments[0] }
        given(lobbyMapper.mapToDto(anyLobbyGame())).willAnswer { dtoFor(it.arguments[0] as LobbyGame) }
        given(lobbyMapper.mapToFilter(nn(any(LobbyGameDto::class.java)))).willReturn(LobbyFilterDto())
        given(lobbyRepository.findPosition(anyText(), anyText())).willReturn(2)

        // The broadcast walks the cached filter hash; an empty one keeps it a no-op.
        given(redisTemplate.opsForHash<Any, Any>()).willReturn(hashOps)
        given(hashOps.entries(anyText())).willReturn(mutableMapOf())
    }

    private fun anyUser(): User = nn(any(User::class.java))

    private fun anyAmount(): BigDecimal = nn(any(BigDecimal::class.java))

    private fun anyLobbyGame(): LobbyGame = nn(any(LobbyGame::class.java))

    private fun anyText(): String = nn(anyString())

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @Test
    fun `a stranger cannot boost someone else's game`() {
        given(accountLockProvider.lockFor(8L)).willReturn(null)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(lobbyGame())

        assertThatThrownBy {
            service.setGameCommission(stranger, LobbyCommissionDto(id = "g1", commission = BigDecimal.ONE))
        }.isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.FORBIDDEN)

        // The refusal comes before any money moves.
        verifyNoInteractions(moneyService)
    }

    @Test
    fun `the creator adds to the standing bid and pays for it`() {
        val game = lobbyGame(commission = BigDecimal("4"))

        givenBoostable(game)

        val result = service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal("11")))

        val saved = ArgumentCaptor.forClass(LobbyGame::class.java)

        verify(lobbyRepository).saveAndFlush(nn(saved.capture()))

        // Added to the existing bid, not replacing it.
        assertThat(saved.value.commission).isEqualByComparingTo(BigDecimal("15"))
        assertThat(result.position).isEqualTo(2)

        verify(moneyService).reserve(nn(eq(owner)), nn(eq("g1")), nn(eq(BigDecimal("11"))))
    }

    @Test
    fun `the games this boost jumped over are told they have been outbid`() {
        // The boost panel promises it in writing: "another player can boost
        // past you. We'll tell you if you slip, so you can decide whether to
        // top up." Nothing used to.
        val game = lobbyGame(commission = BigDecimal("4"))

        givenBoostable(game)
        given(lobbyRepository.findOutbidByBoost("g1", BigDecimal("4"), BigDecimal("15")))
            .willReturn(listOf(otherGame("g2", stranger, "9")))

        service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal("11")))

        val outbid = published.filterIsInstance<LobbyGameOutbidEvent>().single()

        assertThat(outbid.outbidUserId).isEqualTo(stranger.id)
        assertThat(outbid.lobbyGameId).isEqualTo("g2")
        assertThat(outbid.byUserId).isEqualTo(owner.id)
        assertThat(outbid.byCommission).isEqualByComparingTo("15")
    }

    @Test
    fun `a boost that overtook nobody tells nobody`() {
        val game = lobbyGame(commission = BigDecimal("4"))

        givenBoostable(game)
        given(lobbyRepository.findOutbidByBoost(anyText(), anyAmount(), anyAmount())).willReturn(emptyList())

        service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal("11")))

        assertThat(published.filterIsInstance<LobbyGameOutbidEvent>()).isEmpty()
    }

    @Test
    fun `a game that is no longer waiting cannot be boosted`() {
        given(accountLockProvider.lockFor(7L)).willReturn(null)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(lobbyGame(status = LobbyGameStatus.ACCEPTED))

        assertThatThrownBy {
            service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal.ONE))
        }.isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verifyNoInteractions(moneyService)
    }

    @Test
    fun `a negative amount is refused instead of paying the caller`() {
        given(accountLockProvider.lockFor(7L)).willReturn(null)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(lobbyGame())

        assertThatThrownBy {
            service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal("-50")))
        }.isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        // `hasMoneyOnBalance` would have said yes — any balance is >= a negative —
        // and `reserve` would then have subtracted it, crediting the owner and
        // dropping their own bid. Nothing may reach the ledger.
        verifyNoInteractions(moneyService)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
    }

    @Test
    fun `a zero amount is refused rather than writing a no-op boost`() {
        given(accountLockProvider.lockFor(7L)).willReturn(null)
        given(lobbyRepository.findByIdForUpdate("g1")).willReturn(lobbyGame())

        assertThatThrownBy {
            service.setGameCommission(owner, LobbyCommissionDto(id = "g1", commission = BigDecimal.ZERO))
        }.isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)

        verifyNoInteractions(moneyService)
        verify(lobbyRepository, never()).saveAndFlush(anyLobbyGame())
    }
}
