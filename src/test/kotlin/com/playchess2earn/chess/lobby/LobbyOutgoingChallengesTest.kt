package com.playchess2earn.chess.lobby

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.lobby.dto.LobbyGameCreateDto
import com.playchess2earn.chess.lobby.dto.LobbyGameDto
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.user.UserService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.redis.core.RedisTemplate
import org.springframework.http.HttpStatus
import java.math.BigDecimal

/**
 * What the sender of a direct challenge sees of it (EG-800).
 *
 * A challenge used to be visible only to the player it named: the sender had
 * no list of what they had sent, no way to take one back, and a second one to
 * the same player was turned away in words the client could only show as a
 * generic failure.
 */
class LobbyOutgoingChallengesTest {
    private val lobbyRepository = mock(LobbyRepository::class.java)
    private val lobbyMapper = mock(LobbyMapper::class.java)
    private val accountLockProvider = mock(AccountLockProvider::class.java)

    @Suppress("UNCHECKED_CAST")
    private val redisTemplate = mock(RedisTemplate::class.java) as RedisTemplate<String, Any>

    private val service =
        LobbyService(
            lobbyRepository = lobbyRepository,
            lobbyMapper = lobbyMapper,
            moneyService = mock(MoneyService::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            objectMapper = mock(ObjectMapper::class.java),
            redisTemplate = redisTemplate,
            userService = mock(UserService::class.java),
            userRepository = mock(UserRepository::class.java),
            accountLockProvider = accountLockProvider,
            recordingPolicy = RecordingPolicy(RecordingProperties(enforceForStakes = false), AntiCheatProperties()),
            geoGuard = mock(GeoGuard::class.java),
            responsibleGuard = mock(ResponsibleGuard::class.java),
            limits = LobbyLimitsProperties(),
            antiCheat = AntiCheatProperties(),
            seatCapture = mock(SeatCaptureService::class.java),
            fullSeats = mock(FullSeatGuard::class.java),
            self = mock(LobbyService::class.java),
        )

    private val alice = User(id = 7L, email = "a@example.com", nickname = "alice", roles = listOf(UserRole.USER))

    @Test
    fun `the sender's outgoing list is their own waiting challenges, newest first`() {
        val rows = listOf(challengeRow("newer"), challengeRow("older"))
        val dtos = listOf(mock(LobbyGameDto::class.java), mock(LobbyGameDto::class.java))

        given(
            lobbyRepository.findByCreatorNicknameAndTypeAndStatusOrderByCreatedAtDesc(
                "alice",
                GameType.CHALLENGE,
                LobbyGameStatus.WAIT,
            ),
        ).willReturn(rows)
        given(lobbyMapper.mapToDtos(rows)).willReturn(dtos)

        assertThat(service.getOutgoingChallenges(alice)).isEqualTo(dtos)
    }

    @Test
    fun `a second challenge to a player who has not answered the first is refused with a code the client can name`() {
        given(accountLockProvider.lockFor(anyLong())).willReturn(null)
        given(
            lobbyRepository.existsByCreatorNicknameAndNicknameToChallengeAndStatus(
                "alice",
                "bob",
                LobbyGameStatus.WAIT,
            ),
        ).willReturn(true)

        assertThatThrownBy { service.createGame(alice, challenge()) }
            .isInstanceOfSatisfying(CodedApiException::class.java) {
                assertThat(it.code).isEqualTo(ApiErrorCode.CHALLENGE_ALREADY_SENT)
                assertThat(it.statusCode).isEqualTo(HttpStatus.BAD_REQUEST)
            }
    }

    private fun challenge() =
        LobbyGameCreateDto(
            bet = BigDecimal.ZERO,
            time = 180_000,
            timeIncrement = 0,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            type = GameType.CHALLENGE,
            nicknameToChallenge = "bob",
        )

    private fun challengeRow(id: String) =
        LobbyGame(
            id = id,
            bet = BigDecimal.ZERO,
            time = 180_000,
            timeIncrement = 0,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = alice.nickname,
            nicknameToChallenge = "bob",
            type = GameType.CHALLENGE,
            creator = alice,
        )
}
