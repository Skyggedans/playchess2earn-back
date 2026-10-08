package com.playchess2earn.chess.analysis

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.game.copy
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.event.AnalyzeGameEvent
import com.playchess2earn.chess.shared.replica.Replica
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.math.BigDecimal
import java.time.Clock
import java.util.Optional

/**
 * Where a round's positions come from when it goes to the engine.
 *
 * A crazyhouse round is rebuilt by replaying its moves, drops and all, the
 * way a classic one is: scalachess writes both hands into every position,
 * and the hands follow from the moves, so the replay needs nothing the rows
 * do not hold. A round analysed on demand after a game played with the live
 * evaluator off has no stored positions to fall back on.
 */
class GameAnalysisInputsTest {
    private val gameRepository = mock(GameRepository::class.java)

    private val service =
        GameAnalysisService(
            client = mock(AnalysisEngineClient::class.java),
            fenReplay = FenReplay(object : LichessMapper() {}),
            gameAnalysisRepository = mock(GameAnalysisRepository::class.java),
            gameRepository = gameRepository,
            objectMapper = ObjectMapper(),
            positionEvaluationRepository = mock(PositionEvaluationRepository::class.java),
            properties = AnalysisProperties(),
            autoProperties = AnalysisAutoProperties(),
            antiCheat = AntiCheatProperties(),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            analysisExecutor = mock(ThreadPoolTaskExecutor::class.java),
            replica = mock(Replica::class.java),
            clock = Clock.systemUTC(),
            self = mock(GameAnalysisService::class.java),
        )

    @Test
    fun `a crazyhouse round goes to the engine replayed, drops and hands included`() {
        given(gameRepository.findById("g1")).willReturn(Optional.of(crazyhouseRound()))

        val inputs = service.loadInputs(AnalyzeGameEvent("g1", 1))

        assertThat(inputs).isNotNull
        assertThat(inputs!!.variant).isEqualTo("crazyhouse")
        assertThat(inputs.ucis).containsExactly("e2e4", "d7d5", "e4d5", "d8d5", "P@e3", "P@e4")
        assertThat(inputs.fens).hasSize(6)
        assertThat(inputs.fens[3]).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR/Pp w KQkq - 0 3")
        assertThat(inputs.fens[5]).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/4p3/4P3/PPPP1PPP/RNBQKBNR/ w KQkq - 0 4")
    }

    /** e4 d5 exd5 Qxd5, then each side drops the pawn it took. */
    private fun crazyhouseRound(): Game {
        val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
        val game =
            Game(
                id = "g1",
                lobby =
                    LobbyGame(
                        id = "g1",
                        bet = BigDecimal.ZERO,
                        timeLimit = GameTimeLimit.UNLIMITED,
                        variant = GameVariant.CRAZY_HOUSE,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.UNLIMITED,
                status = GameStatus.RESIGN,
                whitePlayerNickname = "alice",
                blackPlayerNickname = "bob",
            )
        val plies =
            listOf(
                Triple("e2e4", "e4", 'P'),
                Triple("d7d5", "d5", 'p'),
                Triple("e4d5", "exd5", 'P'),
                Triple("d8d5", "Qxd5", 'q'),
                Triple("P@e3", "P@e3", 'P'),
                Triple("P@e4", "P@e4", 'p'),
            )

        return game.copy(
            allMoves =
                plies.mapIndexed { index, (uci, san, piece) ->
                    val isDrop = uci[1] == '@'

                    GameMove(
                        gameId = "g1",
                        roundNumber = 1,
                        number = index + 1,
                        game = game,
                        fromSquare = if (isDrop) null else uci.substring(0, 2),
                        toSquare = if (isDrop) uci.substring(2) else uci.substring(2, 4),
                        piece = piece,
                        isDrop = if (isDrop) true else null,
                        san = san,
                        uci = uci,
                        side = if (index % 2 == 0) GameSide.WHITE else GameSide.BLACK,
                        time = index.toLong(),
                        whitePlayerTime = 0,
                        blackPlayerTime = 0,
                    )
                },
        )
    }
}
