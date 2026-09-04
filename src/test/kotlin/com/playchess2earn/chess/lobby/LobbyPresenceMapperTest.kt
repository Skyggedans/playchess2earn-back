package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.presence.OnlinePresenceService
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
import java.time.Instant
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
    private val presence = mock(OnlinePresenceService::class.java)
    private val mapper = LobbyMapperImpl(UserMapperImpl())

    init {
        ReflectionTestUtils.setField(mapper, "registry", registry)
        ReflectionTestUtils.setField(mapper, "presence", presence)
    }

    private fun player(
        rating: Int = 2150,
        title: String? = null,
    ) = User(
        id = 7L,
        email = "creator@example.com",
        nickname = "creator",
        roles = listOf(UserRole.USER),
        reputation = 64,
        rating = rating,
        title = title,
    )

    private fun gameFor(creator: User) =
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

    private val creator = player()
    private val game = gameFor(creator)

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
    fun `every path carries the badge the rating earns`() {
        // The widget and the column both existed; the row simply never carried
        // the value, so a titled player showed up bare in the lobby.
        assertThat(mapper.mapToDto(game).creator.title).isEqualTo("FM")
        assertThat(mapper.mapToStompDto(game).creator?.title).isEqualTo("FM")
        assertThat(mapper.mapToStompDto(mapper.mapToDto(game)).creator?.title).isEqualTo("FM")
    }

    @Test
    fun `a verified title outranks the tier the rating would have earned`() {
        val titled = gameFor(player(rating = 1263, title = "GM"))

        assertThat(mapper.mapToDto(titled).creator.title).isEqualTo("GM")
    }

    @Test
    fun `an ordinary rating earns no badge rather than an empty one`() {
        val ordinary = gameFor(player(rating = 1400))

        assertThat(mapper.mapToDto(ordinary).creator.title).isNull()
    }

    @Test
    fun `an away creator carries when they were last at the board`() {
        given(presence.lastSeenAt(7L)).willReturn(Instant.parse("2026-08-23T11:48:00Z"))

        assertThat(mapper.mapToDto(game).creator.presence?.lastSeenAt)
            .isEqualTo(Instant.parse("2026-08-23T11:48:00Z").toEpochMilli())
    }

    @Test
    fun `a connected creator carries no stamp, because it would contradict the dot`() {
        // The server stamps on connect as well as on disconnect, so for a live
        // session the stamp is when it opened -- "last seen 20 minutes ago"
        // under a green dot is a contradiction, not a detail.
        givenConnected()
        given(presence.lastSeenAt(7L)).willReturn(Instant.parse("2026-08-23T11:48:00Z"))

        assertThat(mapper.mapToDto(game).creator.presence?.lastSeenAt).isNull()
    }

    @Test
    fun `the stamp survives both routes to a realtime frame`() {
        given(presence.lastSeenAt(7L)).willReturn(Instant.parse("2026-08-23T11:48:00Z"))

        val expected = Instant.parse("2026-08-23T11:48:00Z").toEpochMilli()

        assertThat(mapper.mapToStompDto(game).creator?.lastSeenAt).isEqualTo(expected)
        assertThat(mapper.mapToStompDto(mapper.mapToDto(game)).creator?.lastSeenAt).isEqualTo(expected)
    }

    @Test
    fun `a seated player is not enriched with a stamp`() {
        // Only the creator seat advertises itself; the others are not this
        // row's business.
        assertThat(mapper.mapToDto(game).whitePlayer).isNull()
        assertThat(mapper.mapToDto(game).blackPlayer).isNull()
    }

    @Test
    fun `an empty seat is still reported offline`() {
        givenConnected()

        val dto = mapper.mapToDto(game)

        assertThat(dto.whitePlayerOnline).isFalse()
        assertThat(dto.blackPlayerOnline).isFalse()
    }
}
