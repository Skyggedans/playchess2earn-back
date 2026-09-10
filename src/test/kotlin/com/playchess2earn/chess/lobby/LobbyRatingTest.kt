package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.lobby.dto.LobbyRatingDto
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

/**
 * Whether a board says out loud that it is rated.
 *
 * The client has had a slot for this since it was written and nothing ever
 * filled it, so every game — staked or not — arrived labelled casual while
 * Glicko-2 moved underneath the two players. Asserted against `isRated` rather
 * than against a stake, so the tournament arm cannot drift away from it.
 */
class LobbyRatingTest {
    private fun lobby(
        bet: String,
        type: GameType = GameType.PUBLIC,
    ) = LobbyGame(
        id = "l1",
        bet = BigDecimal(bet),
        timeLimit = GameTimeLimit.LIMITED,
        variant = GameVariant.CLASSIC,
        recordable = true,
        side = GameSideSelection.RANDOM,
        creatorNickname = "alice",
        type = type,
        creator = User(id = 1, email = "a@x", nickname = "alice", roles = listOf(UserRole.USER)),
    ).also { it.createdAt = java.util.Date() }

    @Test
    fun `a staked board is rated`() {
        val lobby = lobby("10")

        assertThat(lobby.isRated).isTrue()
        assertThat(LobbyRatingDto.of(lobby.isRated)).isEqualTo(LobbyRatingDto.RATED)
    }

    @Test
    fun `a free board is casual`() {
        val lobby = lobby("0")

        assertThat(lobby.isRated).isFalse()
        assertThat(LobbyRatingDto.of(lobby.isRated)).isEqualTo(LobbyRatingDto.CASUAL)
    }

    @Test
    fun `a free tournament board is still rated`() {
        // The tournament holds the money, so the board carries no stake — and
        // rating it on the stake alone would make every arena game casual.
        val lobby = lobby("0", type = GameType.TOURNAMENT)

        assertThat(LobbyRatingDto.of(lobby.isRated)).isEqualTo(LobbyRatingDto.RATED)
    }

    @Test
    fun `the mapper actually stamps it, on every route to a frame`() {
        // The regression this guards: a second value-returning @AfterMapping is
        // generated but never called, because MapStruct returns from the first
        // one. The field stayed null and every board read as casual.
        val mapper = LobbyMapperImpl(com.playchess2earn.chess.user.UserMapperImpl())
        // The presence lookup is field-injected and dereferenced with !!, so a
        // hand-built mapper needs it before any route runs.
        org.springframework.test.util.ReflectionTestUtils.setField(
            mapper,
            "registry",
            org.mockito.Mockito.mock(org.springframework.messaging.simp.user.SimpUserRegistry::class.java),
        )

        val staked = lobby("10")

        assertThat(mapper.mapToDto(staked).rating).isEqualTo(LobbyRatingDto.RATED)
        assertThat(mapper.mapToStompDto(staked).rating).isEqualTo(LobbyRatingDto.RATED)
        assertThat(mapper.mapToStompDto(mapper.mapToDto(staked)).rating).isEqualTo(LobbyRatingDto.RATED)

        val free = lobby("0")
        assertThat(mapper.mapToDto(free).rating).isEqualTo(LobbyRatingDto.CASUAL)
        assertThat(mapper.mapToStompDto(free).rating).isEqualTo(LobbyRatingDto.CASUAL)
    }
}
