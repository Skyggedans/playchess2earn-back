package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.BDDMockito.given
import org.mockito.InOrder
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.redisson.api.RedissonClient
import java.math.BigDecimal
import java.time.Duration
import java.util.Optional

/**
 * The money half of matchmaking. Two moments, and both of them have to be exact:
 * a confirmed pairing becomes a game with both stakes on it, and a failed one
 * gives every cent back.
 */
class MatchmakingSettlementTest {
    private val redis = FakeRedis()
    private val queue = MatchmakingQueueService(redis.template, mock(RedissonClient::class.java))
    private val store = MatchmakingStore(redis.template)
    private val lobbyService = mock(LobbyService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val userRepository = mock(UserRepository::class.java)

    private val properties =
        MatchmakingProperties(
            declineCooldown = Duration.ofSeconds(60),
            seekTtl = Duration.ofMinutes(10),
        )

    private val settlement =
        MatchmakingSettlement(
            queue = queue,
            store = store,
            lobbyService = lobbyService,
            moneyService = moneyService,
            properties = properties,
            antiCheat = AntiCheatProperties(),
            userRepository = userRepository,
        )

    private val alice = user(1L, "winged004")
    private val bob = user(2L, "qwerty56")

    private val pairing =
        MatchmakingPairing(
            id = "p1",
            white = seek("s1", alice.id!!),
            black = seek("s2", bob.id!!),
            expiresAtEpochMs = Long.MAX_VALUE,
            whiteAccepted = true,
            blackAccepted = true,
        )

    @BeforeEach
    fun setUp() {
        given(userRepository.findById(1L)).willReturn(Optional.of(alice))
        given(userRepository.findById(2L)).willReturn(Optional.of(bob))

        store.savePairing(pairing, Duration.ofMinutes(1))
    }

    @Test
    fun `a confirmed pairing becomes one ordinary staked game on the agreed terms`() {
        givenLobbyGame()

        val gameId = settlement.start(pairing)

        assertThat(gameId).isEqualTo("g4me")

        // The seeker's own terms, seated as the pairing decided. Nothing about a
        // matchmade game should rate, settle or display differently from one
        // found by hand on the board, which is why this goes through the same
        // lobby seam a tournament pairing does.
        verify(lobbyService).createMatchmakingPairing(
            white = alice,
            black = bob,
            bet = BigDecimal.TEN,
            variant = GameVariant.CLASSIC,
            timeLimit = GameTimeLimit.LIMITED,
            timeMs = 600_000,
            timeIncrementMs = 1_000,
            recordable = false,
        )
    }

    @Test
    fun `a confirmed pairing hands each player's declaration to the lobby`() {
        givenLobbyGame()

        // Each seat is held to what its own player declared (GR-PRES-17): the
        // white seeker said their device can share a screen, the black seeker's
        // client said nothing.
        val declared =
            pairing.copy(
                white = seek("s1", alice.id!!, recordable = true, screenCapable = true),
                black = seek("s2", bob.id!!, recordable = true),
            )

        settlement.start(declared)

        verify(lobbyService).createMatchmakingPairing(
            white = alice,
            black = bob,
            bet = BigDecimal.TEN,
            variant = GameVariant.CLASSIC,
            timeLimit = GameTimeLimit.LIMITED,
            timeMs = 600_000,
            timeIncrementMs = 1_000,
            recordable = true,
            whiteScreenCapable = true,
            blackScreenCapable = null,
        )
    }

    @Test
    fun `both stakes move from the pairing onto the game, in that order`() {
        givenLobbyGame()

        settlement.start(pairing)

        // Release first, then re-take. The other order would demand funds the
        // player has, but which are still held under the pairing.
        val order: InOrder = inOrder(moneyService)

        order.verify(moneyService).cancelReserve(MoneyService.REF_MATCHMAKING, "p1")
        order.verify(moneyService).reserve(alice, "g4me", BigDecimal.TEN)
        order.verify(moneyService).reserve(bob, "g4me", BigDecimal.TEN)
    }

    @Test
    fun `a started pairing leaves nothing behind`() {
        givenLobbyGame()

        settlement.start(pairing)

        assertThat(store.pairing("p1")).isNull()
        assertThat(store.pairingOfUser(1L)).isNull()
        assertThat(store.pairingOfUser(2L)).isNull()
    }

    @Test
    fun `unwinding refunds whoever had paid`() {
        settlement.unwind(pairing)

        // Whole-reference refund: it does not matter which of the two confirmed,
        // or whether both did.
        verify(moneyService).cancelReserve(MoneyService.REF_MATCHMAKING, "p1")
    }

    @Test
    fun `unwinding puts both players back in the queue rather than dropping them`() {
        settlement.unwind(pairing)

        assertThat(store.seekOfUser(1L)?.id).isEqualTo("s1")
        assertThat(store.seekOfUser(2L)?.id).isEqualTo("s2")
        assertThat(queue.waitingCount(pairing.white.criteria.pool)).isEqualTo(2)
    }

    @Test
    fun `unwinding keeps the pair apart so the engine does not re-offer them instantly`() {
        settlement.unwind(pairing)

        assertThat(store.onCooldown(1L, 2L)).isTrue()
        // Symmetric — it does not matter who declined.
        assertThat(store.onCooldown(2L, 1L)).isTrue()
    }

    @Test
    fun `unwinding clears the pairing`() {
        settlement.unwind(pairing)

        assertThat(store.pairing("p1")).isNull()
    }

    @Test
    fun `a pairing feeds the average wait with the shorter of the two waits`() {
        givenLobbyGame()

        // The opener waited; the arrival did not. Quoting the opener's wait would
        // tell a newcomer to expect a queue they will not join.
        val now = System.currentTimeMillis()
        val waited =
            pairing.copy(
                white = pairing.white.copy(queuedAtEpochMs = now - 30_000),
                black = pairing.black.copy(queuedAtEpochMs = now - 4_000),
            )

        settlement.start(waited)

        assertThat(queue.averageWaitSeconds(pairing.white.criteria.pool)).isBetween(3, 5)
    }

    private fun givenLobbyGame() {
        given(
            lobbyService.createMatchmakingPairing(
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any()),
                nn(ArgumentMatchers.any()),
                ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyInt(),
                ArgumentMatchers.anyBoolean(),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).willReturn(
            LobbyGame(
                id = "g4me",
                bet = BigDecimal.TEN,
                creator = alice,
                creatorNickname = alice.nickname,
                acceptedNickname = bob.nickname,
                recordable = false,
                side = GameSideSelection.WHITE,
                time = 600_000,
                timeIncrement = 1_000,
                timeLimit = GameTimeLimit.LIMITED,
                variant = GameVariant.CLASSIC,
                whitePlayer = alice,
                blackPlayer = bob,
                status = LobbyGameStatus.ACCEPTED,
                type = GameType.PUBLIC,
            ),
        )
    }

    private fun seek(
        id: String,
        userId: Long,
        recordable: Boolean = false,
        screenCapable: Boolean? = null,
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
                screenCapable = screenCapable,
            ),
        queuedAtEpochMs = System.currentTimeMillis(),
    )

    private fun user(
        id: Long,
        nickname: String,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
