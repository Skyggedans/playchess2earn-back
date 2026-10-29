package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration

/**
 * Who already holds a Full seat (GR-PRES-18, EG-639): a Full board of their
 * own still waiting, a Full search or a Full match offer standing, or a Full
 * game they sit at that is being played or about to start.
 *
 * One grant belongs to one room, so one "Stop sharing" must never lapse two
 * games. Off tables are not limited, and an Off board, search or game counts
 * for nothing here.
 */
class FullSeatGuardTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val store = MatchmakingStore(FakeRedis().template)
    private var seatedAtLiveBoard = false

    private val guard =
        FullSeatGuard(
            lobbyRepository = lobbyRepository,
            store = store,
            liveSeats = LiveRecordableSeatPort { seatedAtLiveBoard },
        )

    @Test
    fun `a player waiting at a Full board of their own holds a Full seat`() {
        given(lobbyRepository.existsByCreatorIdAndRecordableAndStatus(7L, true, LobbyGameStatus.WAIT)).willReturn(true)

        assertRefused(7L)
    }

    @Test
    fun `a player searching for a Full game holds a Full seat`() {
        store.saveSeek(seek(id = "s7", userId = 7L, recordable = true), TTL)

        assertRefused(7L)
    }

    @Test
    fun `a player offered a Full pairing holds a Full seat`() {
        store.savePairing(
            MatchmakingPairing(
                id = "p1",
                white = seek(id = "s8", userId = 8L, recordable = true),
                black = seek(id = "s7", userId = 7L, recordable = true),
                expiresAtEpochMs = 0,
            ),
            TTL,
        )

        assertRefused(7L)
        assertRefused(8L)
    }

    @Test
    fun `a player seated at a live Full board holds a Full seat`() {
        seatedAtLiveBoard = true

        assertRefused(7L)
    }

    @Test
    fun `an Off board, an Off search and an Off game hold nothing`() {
        given(lobbyRepository.existsByCreatorIdAndRecordableAndStatus(7L, false, LobbyGameStatus.WAIT)).willReturn(true)
        store.saveSeek(seek(id = "s7", userId = 7L, recordable = false), TTL)
        store.savePairing(
            MatchmakingPairing(
                id = "p1",
                white = seek(id = "s7", userId = 7L, recordable = false),
                black = seek(id = "s8", userId = 8L, recordable = false),
                expiresAtEpochMs = 0,
            ),
            TTL,
        )

        assertThatCode { guard.requireNoneHeld(7L) }.doesNotThrowAnyException()
        assertThatCode { guard.requireNoneHeld(8L) }.doesNotThrowAnyException()
    }

    @Test
    fun `the claim takes the player's own lock`() {
        guard.claim(7L)

        verify(lobbyRepository).lockFullSeat(7L)
    }

    private fun assertRefused(userId: Long) {
        assertThatThrownBy { guard.requireNoneHeld(userId) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.statusCode).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.code).isEqualTo(ApiErrorCode.FULL_TABLE_HELD)
            }
    }

    private fun seek(
        id: String,
        userId: Long,
        recordable: Boolean,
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
                side = GameSideSelection.RANDOM,
            ),
        queuedAtEpochMs = 0,
    )

    private companion object {
        val TTL: Duration = Duration.ofMinutes(10)
    }
}
