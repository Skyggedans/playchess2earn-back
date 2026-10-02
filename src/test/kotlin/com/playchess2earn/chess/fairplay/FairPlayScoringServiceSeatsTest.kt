package com.playchess2earn.chess.fairplay

import com.playchess2earn.chess.analysis.GameAnalysis
import com.playchess2earn.chess.analysis.GameAnalysisId
import com.playchess2earn.chess.analysis.GameAnalysisRepository
import com.playchess2earn.chess.analysis.GameAnalysisStatus
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameMove
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.game.LichessMapper
import com.playchess2earn.chess.game.copy
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.rating.UserRatingRepository
import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.util.Optional

/**
 * A round is scored for the players who sat in it (EG-501).
 *
 * Scoring runs once the round's analysis is ready — by then the next round may
 * well be under way, and every rematch swaps the colours. Reading the seats off
 * the game's row would file white's play under whoever sits white NOW: one
 * player's engine match rate on the other's record.
 */
class FairPlayScoringServiceSeatsTest {
    private val properties = FairPlayProperties()
    private val gameRepository = mock(GameRepository::class.java)
    private val gameRoundRepository = mock(GameRoundRepository::class.java)
    private val analyses = mock(GameAnalysisRepository::class.java)
    private val reports = mock(FairPlayReportRepository::class.java)

    private val service =
        FairPlayScoringService(
            gameRepository = gameRepository,
            gameRoundRepository = gameRoundRepository,
            gameAnalysisRepository = analyses,
            reportRepository = reports,
            userRatingRepository = mock(UserRatingRepository::class.java),
            extractor = PlyFeatureExtractor(object : LichessMapper() {}),
            difficultyModel = ProxyDifficultyModel(properties),
            timingSignal = TimingSignal(properties),
            matchRateSignal = MatchRateSignal(properties),
            consistencySignal = ConsistencySignal(properties),
            baselineSignal = BaselineSignal(properties),
            contextWeight = ContextWeight(properties),
            objectMapper = JacksonMapper().mapper(),
            properties = properties,
            antiCheat = AntiCheatProperties(),
        )

    private val alice = User(id = 1L, email = "alice@example.com", nickname = "alice", roles = listOf(UserRole.USER))
    private val bob = User(id = 2L, email = "bob@example.com", nickname = "bob", roles = listOf(UserRole.USER))

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    @BeforeEach
    fun setUp() {
        // Round 2 is being played with the colours swapped: bob white now.
        val game =
            Game(
                id = "g1",
                lobby =
                    LobbyGame(
                        id = "g1",
                        bet = BigDecimal.TEN,
                        timeLimit = GameTimeLimit.LIMITED,
                        time = 180_000,
                        variant = GameVariant.CLASSIC,
                        recordable = false,
                        side = GameSideSelection.RANDOM,
                        creatorNickname = "alice",
                        type = GameType.PUBLIC,
                        creator = alice,
                        whitePlayer = bob,
                        blackPlayer = alice,
                    ),
                allMoves = emptyList(),
                timeLimit = GameTimeLimit.LIMITED,
                status = GameStatus.PROGRESS,
                currentRoundNumber = 2,
                whitePlayerNickname = "bob",
                blackPlayerNickname = "alice",
            )
        val round1Moves =
            listOf(
                move(game, 1, "e2e4", GameSide.WHITE),
                move(game, 2, "e7e5", GameSide.BLACK),
            )

        // Round 1 had alice white.
        val round1 =
            GameRound(game = game, number = 1, status = GameStatus.RESIGN).also {
                it.whitePlayerId = alice.id
                it.blackPlayerId = bob.id
                it.whitePlayerNickname = "alice"
                it.blackPlayerNickname = "bob"
            }

        given(gameRepository.findById("g1")).willReturn(Optional.of(game.copy(allMoves = round1Moves)))
        given(gameRoundRepository.findByGameIdAndNumber("g1", 1)).willReturn(round1)
        given(analyses.findById(GameAnalysisId("g1", 1))).willReturn(
            Optional.of(GameAnalysis(gameId = "g1", roundNumber = 1, status = GameAnalysisStatus.READY).also { it.movesJson = "[]" }),
        )
        given(reports.findById(nn(any(FairPlayReportId::class.java)))).willReturn(Optional.empty())
        given(reports.save(nn(any(FairPlayReport::class.java)))).willAnswer { it.arguments[0] }
    }

    private fun move(
        game: Game,
        number: Int,
        uci: String,
        side: GameSide,
    ) = GameMove(
        gameId = "g1",
        roundNumber = 1,
        number = number,
        game = game,
        fromSquare = uci.substring(0, 2),
        toSquare = uci.substring(2, 4),
        piece = 'P',
        san = uci,
        uci = uci,
        side = side,
        time = number * 1_000L,
        whitePlayerTime = 180_000,
        blackPlayerTime = 180_000,
    )

    @Test
    fun `a round is filed under the players who sat in it`() {
        val filed = service.score("g1", 1).associateBy { it.side }

        assertThat(filed.getValue(GameSide.WHITE).nickname).isEqualTo("alice")
        assertThat(filed.getValue(GameSide.WHITE).userId).isEqualTo(alice.id)
        assertThat(filed.getValue(GameSide.BLACK).nickname).isEqualTo("bob")
        assertThat(filed.getValue(GameSide.BLACK).userId).isEqualTo(bob.id)
    }
}
