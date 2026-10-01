package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.messaging.simp.user.SimpUserRegistry
import org.springframework.test.util.ReflectionTestUtils
import java.math.BigDecimal

/**
 * An offer travels with its id (EG-478). The answer to it names the id back,
 * and the server refuses an answer naming another offer than the one standing
 * — so every frame that shows the offer must carry it: the full one a
 * subscriber gets and the short one an offer is announced on.
 */
class GameMapperOfferIdTest {
    private val objectMapper = JacksonMapper().mapper()

    private val mapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    private fun board(
        status: GameStatus,
        offerNickname: String?,
        offerId: String?,
    ) = Game(
        id = "g1",
        lobby =
            LobbyGame(
                id = "g1",
                bet = BigDecimal.ZERO,
                timeLimit = GameTimeLimit.UNLIMITED,
                time = 0,
                variant = GameVariant.CLASSIC,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "alice",
                type = GameType.PUBLIC,
                creator = alice,
                whitePlayer = alice,
                blackPlayer = bob,
            ),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.UNLIMITED,
        status = status,
        offerNickname = offerNickname,
        offerId = offerId,
        whitePlayerNickname = "alice",
        blackPlayerNickname = "bob",
    )

    @Test
    fun `a standing offer's id rides on the full and the short frame as oid`() {
        val frame = mapper.mapToStompDto(board(GameStatus.OFFER_DRAW, offerNickname = "bob", offerId = "6f1c0e2a"))
        val full = objectMapper.readTree(objectMapper.writeValueAsString(frame))
        val short = objectMapper.readTree(objectMapper.writeValueAsString(mapper.mapToStompShortDto(frame)))

        assertThat(full["oid"].asText()).isEqualTo("6f1c0e2a")
        assertThat(short["oid"].asText()).isEqualTo("6f1c0e2a")
    }

    @Test
    fun `a board with no offer standing frames no id`() {
        val frame = mapper.mapToStompDto(board(GameStatus.PROGRESS, offerNickname = null, offerId = null))
        val short = objectMapper.readTree(objectMapper.writeValueAsString(mapper.mapToStompShortDto(frame)))

        assertThat(short.has("oid")).isFalse()
    }
}
