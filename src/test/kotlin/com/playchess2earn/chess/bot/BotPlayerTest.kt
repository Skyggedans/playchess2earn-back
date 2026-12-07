package com.playchess2earn.chess.bot

import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameAction
import com.playchess2earn.chess.game.GameException
import com.playchess2earn.chess.game.GameInteraction
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.dto.StompGameInteractionDto
import com.playchess2earn.chess.game.dto.StompGameMoveDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.web.StompErrorCode
import com.playchess2earn.chess.user.User
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import java.util.Optional
import java.util.concurrent.Executor

/**
 * The bots' hand on the board (EG-882). Every tick it finds the boards where a
 * bot has the move and plays it once its pause has run, as the seat's own
 * user, naming the ply and the round so a copy can never land twice; and it
 * declines every draw, takeback and rematch a human offers a bot. A turn is
 * claimed before it is played, so two ticks or two replicas play it once,
 * and a move the game refuses lets the claim go for the next tick.
 */
class BotPlayerTest {
    private val gameRepository = mock(GameRepository::class.java)
    private val gameService = mock(GameService::class.java)
    private val botEngine = mock(BotEngine::class.java)
    private val claims = FakeBotClaims()
    private val knight = botUser(BotLevel.MEDIUM)
    private var now = 10_000_000L

    private fun player(properties: BotProperties = BotProperties()) =
        BotPlayer(
            gameRepository = gameRepository,
            gameService = gameService,
            botEngine = botEngine,
            claims = claims,
            properties = properties,
            executor = Executor { it.run() },
            now = { now },
        )

    @BeforeEach
    fun nothingWaiting() {
        given(gameRepository.findAwaitingBotMove(anyList())).willReturn(emptyList())
        given(gameRepository.findAwaitingBotAnswer(anyList())).willReturn(emptyList())
        given(botEngine.chooseMove(anyString(), nn(any()), nn(any()))).willReturn(BotMove("e7", "e5", "e7e5", null))
    }

    @Test
    fun `a bot plays its move once its pause has run, as its seat's user, naming the ply and the round`() {
        waitingMove(botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now - 60_000, fen = AFTER_E4))

        player().tick()

        val move = movedAs(knight)

        assertThat(move.fromSquare).isEqualTo("e7")
        assertThat(move.toSquare).isEqualTo("e5")
        assertThat(move.uci).isEqualTo("e7e5")
        assertThat(move.number).isEqualTo(2)
        assertThat(move.roundNumber).isEqualTo(1)
        verify(botEngine).chooseMove(AFTER_E4, GameVariant.CLASSIC, BotLevel.MEDIUM)
    }

    @Test
    fun `a bot playing white opens the game`() {
        waitingMove(botBoard(knight, zoe, fen = START))
        given(botEngine.chooseMove(anyString(), nn(any()), nn(any()))).willReturn(BotMove("e2", "e4", "e2e4", null))

        player().tick()

        assertThat(movedAs(knight).number).isEqualTo(1)
    }

    @Test
    fun `a turn whose pause has not run yet waits for a later tick`() {
        waitingMove(botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now, fen = AFTER_E4))

        player().tick()

        verify(gameService, never()).moveAs(nn(any()), anyString(), nn(any()))
    }

    @Test
    fun `two ticks, or two replicas, play a turn once`() {
        waitingMove(botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now - 60_000, fen = AFTER_E4))

        player().tick()
        player().tick()

        verify(gameService, times(1)).moveAs(nn(any()), anyString(), nn(any()))
    }

    @Test
    fun `a board that moved on since the scan is left alone`() {
        val scanned = botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now - 60_000, fen = AFTER_E4)

        given(gameRepository.findAwaitingBotMove(anyList())).willReturn(listOf(scanned))
        given(gameRepository.findById("g1")).willReturn(
            Optional.of(botBoard(zoe, knight, sans = listOf("e2e4" to "e4", "e7e5" to "e5"), fen = AFTER_E4)),
        )

        player().tick()

        verify(gameService, never()).moveAs(nn(any()), anyString(), nn(any()))
    }

    @Test
    fun `a move the game refuses lets the turn go for the next tick`() {
        waitingMove(botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now - 60_000, fen = AFTER_E4))
        given(gameService.moveAs(nn(any()), anyString(), nn(any())))
            .willThrow(GameException(StompErrorCode.GAME_STATE_STALE, "stale", "g1"))

        player().tick()

        assertThat(claims.held).isEmpty()
    }

    @Test
    fun `a bot declines a draw a human offers`() {
        waitingAnswer(
            botBoard(zoe, knight, sans = OPENING, status = GameStatus.OFFER_DRAW, offerNickname = "zoe", offerId = "o1"),
        )

        player().tick()

        assertThat(answeredAs(knight)).isEqualTo(
            StompGameInteractionDto(action = GameAction.CANCEL, interaction = GameInteraction.DRAW, offerId = "o1", roundNumber = 1),
        )
    }

    @Test
    fun `a bot declines a takeback a human asks for`() {
        waitingAnswer(
            botBoard(zoe, knight, sans = OPENING, status = GameStatus.OFFER_REVERT_MOVE, offerNickname = "zoe", offerId = "o2"),
        )

        player().tick()

        assertThat(answeredAs(knight).interaction).isEqualTo(GameInteraction.REVERT_MOVE)
        assertThat(answeredAs(knight).action).isEqualTo(GameAction.CANCEL)
    }

    @Test
    fun `a bot declines a rematch`() {
        waitingAnswer(
            botBoard(
                zoe,
                knight,
                sans = OPENING,
                status = GameStatus.RESIGN,
                offerNickname = "zoe",
                offerId = "o3",
                rematchOffered = true,
            ),
        )

        player().tick()

        assertThat(answeredAs(knight)).isEqualTo(
            StompGameInteractionDto(action = GameAction.CANCEL, interaction = GameInteraction.REMATCH, offerId = "o3", roundNumber = 1),
        )
    }

    @Test
    fun `switched off, the bots do nothing`() {
        waitingMove(botBoard(zoe, knight, sans = listOf("e2e4" to "e4"), lastMoveAt = now - 60_000, fen = AFTER_E4))

        player(BotProperties(enabled = false)).tick()

        verifyNoInteractions(gameService)
    }

    private fun waitingMove(game: Game) {
        given(gameRepository.findAwaitingBotMove(anyList())).willReturn(listOf(game))
        given(gameRepository.findById(game.id)).willReturn(Optional.of(game))
    }

    private fun waitingAnswer(game: Game) {
        given(gameRepository.findAwaitingBotAnswer(anyList())).willReturn(listOf(game))
        given(gameRepository.findById(game.id)).willReturn(Optional.of(game))
    }

    private fun movedAs(bot: User): StompGameMoveDto {
        val move = ArgumentCaptor.forClass(StompGameMoveDto::class.java)

        verify(gameService).moveAs(nn(eq(bot)), nn(eq("g1")), nn(move.capture()))

        return move.value
    }

    private fun answeredAs(bot: User): StompGameInteractionDto {
        val answer = ArgumentCaptor.forClass(StompGameInteractionDto::class.java)

        verify(gameService).processInteractionAs(nn(eq(bot)), nn(eq("g1")), nn(answer.capture()))

        return answer.value
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private companion object {
        const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        val OPENING = listOf("e2e4" to "e4", "e7e5" to "e5")
        const val AFTER_E4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"
    }
}
