package com.playchess2earn.chess.bot

import com.playchess2earn.chess.bot.dto.BotGameRequestDto
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyService
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.AccountLockSnapshot
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import kotlin.random.Random

/**
 * `POST /bot-games` (EG-882): a human who found nobody to play is offered a
 * bot, and gets a free, unrated game against the level's account on the side
 * they asked for — a random side drawn here, never by the client. One bot game
 * at a time: while one is still on, the answer is 409 `BOT_GAME_ACTIVE`
 * naming it, so the client can take the player back to it. Only classic and
 * antichess are played; a bot or a service account cannot ask.
 */
class BotGameServiceTest {
    private val lobbyService = mock(LobbyService::class.java)
    private val botAccounts = mock(BotAccounts::class.java)
    private val gameRepository = mock(GameRepository::class.java)
    private val accountLocks = mock(AccountLockProvider::class.java)
    private val claims = FakeBotClaims()
    private val bots = BotLevel.entries.associateWith { botUser(it) }

    private fun service(random: Random = Random(7)) =
        BotGameService(
            lobbyService = lobbyService,
            botAccounts = botAccounts,
            gameRepository = gameRepository,
            accountLockProvider = accountLocks,
            claims = claims,
            random = random,
        )

    @BeforeEach
    fun bots() {
        BotLevel.entries.forEach { given(botAccounts.account(it)).willReturn(bots.getValue(it)) }
        given(
            lobbyService.createBotPairing(
                nn(any()),
                nn(any()),
                nn(any()),
                nn(any()),
                nn(any()),
                anyInt(),
                anyInt(),
            ),
        ).willAnswer {
            LobbyGame(
                id = "botGame1",
                bet = BigDecimal.ZERO,
                timeLimit = it.getArgument(4),
                variant = it.getArgument(3),
                recordable = false,
                side = GameSideSelection.WHITE,
                creatorNickname = "zoe",
                type = GameType.CHALLENGE,
                creator = it.getArgument(2),
                whitePlayer = it.getArgument(0),
                blackPlayer = it.getArgument(1),
            )
        }
    }

    @Test
    fun `a player gets a game against the level's bot on the side they asked for`() {
        val created = service().start(zoe, request(side = GameSideSelection.BLACK, level = BotLevel.HARD))

        assertThat(created.gameId).isEqualTo("botGame1")
        verify(lobbyService).createBotPairing(
            white = bots.getValue(BotLevel.HARD),
            black = zoe,
            creator = zoe,
            variant = GameVariant.CLASSIC,
            timeLimit = GameTimeLimit.LIMITED,
            timeMs = 300_000,
            timeIncrementMs = 3_000,
        )
    }

    @Test
    fun `a random side is drawn on the server, and either seat can come up`() {
        (1..40).forEach { seed -> service(Random(seed)).start(zoe, request(side = GameSideSelection.RANDOM, level = BotLevel.EASY)) }

        val white = ArgumentCaptor.forClass(User::class.java)
        val black = ArgumentCaptor.forClass(User::class.java)

        verify(lobbyService, times(40)).createBotPairing(
            nn(white.capture()),
            nn(black.capture()),
            nn(any()),
            nn(any()),
            nn(any()),
            anyInt(),
            anyInt(),
        )

        val seats = white.allValues.zip(black.allValues)

        assertThat(seats).allSatisfy { (w, b) -> assertThat(listOf(w.nickname, b.nickname)).containsExactlyInAnyOrder("zoe", "bot_rookie") }
        assertThat(seats.map { it.first.nickname }.toSet()).containsExactlyInAnyOrder("zoe", "bot_rookie")
    }

    @ParameterizedTest
    @EnumSource(GameVariant::class, names = ["CLASSIC", "ANTICHESS"], mode = EnumSource.Mode.EXCLUDE)
    fun `a variant the bots do not play is refused`(variant: GameVariant) {
        assertCoded(HttpStatus.BAD_REQUEST, ApiErrorCode.BOT_VARIANT_UNSUPPORTED) {
            service().start(zoe, request(variant = variant))
        }
    }

    @Test
    fun `a player whose bot game is still on is sent back to it`() {
        given(gameRepository.findActiveBotGameId(anyLong(), anyList(), nn(any()))).willReturn("running1")

        assertThatThrownBy { service().start(zoe, request()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.code).isEqualTo(ApiErrorCode.BOT_GAME_ACTIVE)
                assertThat(it.gameId).isEqualTo("running1")
            }

        verifyNoPairing()
    }

    @Test
    fun `a second request while the first is still opening the game is refused as active`() {
        claims.held += "bot_game_start::3"

        assertCoded(HttpStatus.CONFLICT, ApiErrorCode.BOT_GAME_ACTIVE) { service().start(zoe, request()) }
    }

    @Test
    fun `the claim is let go once the game is opened`() {
        service().start(zoe, request())

        assertThat(claims.held).isEmpty()
    }

    @Test
    fun `a bot or a service account cannot ask for a bot`() {
        val canary = User(id = 5L, email = "c@pc2e.local", nickname = "canary", roles = listOf(UserRole.USER, UserRole.SERVICE))

        listOf(botUser(BotLevel.MEDIUM), canary).forEach { caller ->
            assertThatThrownBy { service().start(caller, request()) }
                .isInstanceOf(ApiException::class.java)
                .extracting { (it as ApiException).statusCode }
                .isEqualTo(HttpStatus.FORBIDDEN)
        }

        verifyNoPairing()
    }

    @Test
    fun `a locked account cannot start a bot game`() {
        given(accountLocks.lockFor(3L)).willReturn(mock(AccountLockSnapshot::class.java))

        assertThatThrownBy { service().start(zoe, request()) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.LOCKED)

        verifyNoPairing()
    }

    @Test
    fun `a timed game with no time on the clock is refused`() {
        assertThatThrownBy { service().start(zoe, request(time = 0)) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    private fun request(
        variant: GameVariant = GameVariant.CLASSIC,
        side: GameSideSelection = GameSideSelection.WHITE,
        level: BotLevel = BotLevel.MEDIUM,
        time: Int = 300_000,
    ) = BotGameRequestDto(
        variant = variant,
        timeLimit = GameTimeLimit.LIMITED,
        time = time,
        timeIncrement = 3_000,
        side = side,
        level = level,
    )

    private fun assertCoded(
        status: HttpStatus,
        code: ApiErrorCode,
        call: () -> Unit,
    ) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CodedApiException::class.java) {
            assertThat(it.statusCode).isEqualTo(status)
            assertThat(it.code).isEqualTo(code)
        }

        verifyNoPairing()
    }

    private fun verifyNoPairing() {
        verify(lobbyService, never()).createBotPairing(nn(any()), nn(any()), nn(any()), nn(any()), nn(any()), anyInt(), anyInt())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
