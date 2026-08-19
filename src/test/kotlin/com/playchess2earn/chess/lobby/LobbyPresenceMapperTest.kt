package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.user.SimpUser
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal
import java.util.Date

/**
 * A waiting lobby row has no seated players, so `whitePlayerOnline` and
 * `blackPlayerOnline` are false for every game anyone can actually join — which
 * is why the client used to hardcode a green presence dot. `creatorOnline` is
 * the flag that means something there, and it has to survive all three mapping
 * paths: entity → DTO, entity → STOMP, and DTO → STOMP.
 */
class LobbyPresenceMapperTest {
    private val registry = mock(SimpUserRegistry::class.java)
    private val mapper = LobbyMapperImpl(UserMapperImpl())

    init {
        ReflectionTestUtils.setField(mapper, "registry", registry)
    }

    private val creator =
        User(
            id = 7L,
            email = "creator@example.com",
            nickname = "creator",
            roles = listOf(UserRole.USER),
            reputation = 64,
        )

    private val game =
        LobbyGame(
            id = "g1",
            bet = BigDecimal.TEN,
            timeLimit = GameTimeLimit.LIMITED,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = creator.nickname,
            type = GameType.PUBLIC,
            creator = creator,
        ).apply {
            // Hibernate stamps this on persist; the DTO requires it.
            createdAt = Date()
        }

    private fun givenConnected() {
        given(registry.getUser(creator.email)).willReturn(mock(SimpUser::class.java))
    }

    @Test
    fun `a connected creator is online on the REST row`() {
        givenConnected()

        assertThat(mapper.mapToDto(game).creatorOnline).isTrue()
    }

    @Test
    fun `a creator with no session is offline, not assumed present`() {
        assertThat(mapper.mapToDto(game).creatorOnline).isFalse()
    }

    @Test
    fun `the entity to STOMP path computes presence too`() {
        // MapStruct's @AfterMapping targets one DTO type; without a second hook
        // this path would silently publish nulls.
        givenConnected()

        assertThat(mapper.mapToStompDto(game).creatorOnline).isTrue()
    }

    @Test
    fun `the DTO to STOMP path carries presence through`() {
        givenConnected()

        val dto = mapper.mapToDto(game)

        assertThat(mapper.mapToStompDto(dto).creatorOnline).isTrue()
    }

    @Test
    fun `a realtime row carries the creator's reputation`() {
        // Without it the lobby's reputation column blanks out on every game that
        // arrives over the websocket rather than the REST page.
        assertThat(mapper.mapToStompDto(game).creator?.reputation).isEqualTo(64)
    }

    @Test
    fun `an empty seat is still reported offline`() {
        givenConnected()

        val dto = mapper.mapToDto(game)

        assertThat(dto.whitePlayerOnline).isFalse()
        assertThat(dto.blackPlayerOnline).isFalse()
    }
}
