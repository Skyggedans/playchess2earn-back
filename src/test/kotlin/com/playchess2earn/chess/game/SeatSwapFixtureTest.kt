package com.playchess2earn.chess.game

import com.fasterxml.jackson.databind.JsonNode
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyGameStatus
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.money.MoneyProperties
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
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Date

/**
 * The frames of a series whose rematch swapped the colours (EG-501), for the
 * client's replay harness (`test/fixtures/frames/` in the front repo).
 *
 * Synthesized through the real mappers, from a record built to hold what the
 * client must get right when the seats change in the middle of a match: alice
 * mates as white in round 1; the rematch seats bob white, and bob, white now,
 * moves first; alice mates again, as black. Her two wins stay hers on the
 * board — 1 – 0 after round 1, 0 – 1 when round 2 opens, 0 – 2 at its end.
 */
class SeatSwapFixtureTest {
    private val objectMapper = JacksonMapper().mapper()

    private val gameMapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            ReflectionTestUtils.setField(it, "frameSettings", GameFrameSettings(MoneyProperties(), GameDisconnectProperties()))
        }

    private val generator =
        FrameSequenceGenerator(
            gameMapper = gameMapper,
            lichessMapper = object : LichessMapper() {},
            objectMapper = objectMapper,
        )

    private val alice = User(id = 1L, email = "alice@fixture.invalid", nickname = ALICE, roles = listOf(UserRole.USER), rating = 1500)
    private val bob = User(id = 2L, email = "bob@fixture.invalid", nickname = BOB, roles = listOf(UserRole.USER), rating = 1500)

    /** The lobby as the server keeps it once round 2 has begun: the seats of the round being played. */
    private val lobby =
        LobbyGame(
            id = GAME_ID,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.LIMITED,
            time = TIME_MS,
            timeIncrement = INCREMENT_MS,
            variant = GameVariant.CLASSIC,
            recordable = false,
            side = GameSideSelection.WHITE,
            creatorNickname = ALICE,
            acceptedNickname = BOB,
            status = LobbyGameStatus.ACCEPTED,
            type = GameType.PUBLIC,
            creator = alice,
            whitePlayer = bob,
            blackPlayer = alice,
        ).also { it.createdAt = Date.from(Instant.ofEpochMilli(STARTED_AT)) }

    private val game =
        Game(
            id = GAME_ID,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.FINISH,
            winnerSide = GameSide.BLACK,
            conclusionReason = GameConclusionReason.CHECKMATE,
            currentRoundNumber = 2,
            whitePlayerNickname = BOB,
            blackPlayerNickname = ALICE,
            whitePlayerScore = 0,
            blackPlayerScore = 2,
        )

    /** Round 1, alice white: 1.e4 e5 2.Qh5 Nc6 3.Bc4 Nf6 4.Qxf7#. */
    private val round1Plies =
        """
        e2e4 e4
        e7e5 e5
        d1h5 Qh5
        b8c6 Nc6
        f1c4 Bc4
        g8f6 Nf6
        h5f7 Qxf7#
        """.trimIndent()

    /** Round 2, bob white: 1.f3 e5 2.g4 Qh4#. */
    private val round2Plies =
        """
        f2f3 f3
        e7e5 e5
        g2g4 g4
        d8h4 Qh4#
        """.trimIndent()

    private val moves = plies(1, round1Plies, startAt = STARTED_AT) + plies(2, round2Plies, startAt = ROUND_2_STARTED_AT)

    private val rounds =
        listOf(
            round(1, GameSide.WHITE, white = alice, black = bob, fen = ROUND_1_FEN, endedAt = ROUND_1_ENDED_AT),
            round(2, GameSide.BLACK, white = bob, black = alice, fen = ROUND_2_FEN, endedAt = ROUND_2_ENDED_AT),
        )

    private val frames = generator.synthesize(game.copy(allMoves = moves), rounds)
    private val payloads = frames.map { objectMapper.readTree(it.frame) }

    @Test
    fun `round 1 is framed with alice white`() {
        val round1Start = payloads.first { it["rn"].asInt() == 1 && it.isFull() }
        val round1Last = payloads.last { it["rn"].asInt() == 1 && it.has("lm") }

        assertThat(round1Start["wp"].asText()).isEqualTo(ALICE)
        assertThat(round1Start["bp"].asText()).isEqualTo(BOB)
        assertThat(round1Start["l"]["wp"]["n"].asText()).isEqualTo(ALICE)
        assertThat(round1Last["f"].asText()).isEqualTo(ROUND_1_FEN)
        assertThat(round1Last["ws"].asInt()).isEqualTo(1)
        assertThat(round1Last["bs"].asInt()).isEqualTo(0)
    }

    @Test
    fun `round 2 opens with the seats swapped, bob to move and alice's win beside her name`() {
        val round2Start = payloads.first { it["rn"].asInt() == 2 && it.isFull() && it["m"].size() == 0 && it["s"].asText() == "START" }

        assertThat(round2Start["wp"].asText()).isEqualTo(BOB)
        assertThat(round2Start["bp"].asText()).isEqualTo(ALICE)
        assertThat(round2Start["l"]["wp"]["n"].asText()).isEqualTo(BOB)
        assertThat(round2Start["l"]["bp"]["n"].asText()).isEqualTo(ALICE)
        assertThat(round2Start["c"].asText()).isEqualTo("WHITE")
        assertThat(round2Start["ws"].asInt()).isEqualTo(0)
        assertThat(round2Start["bs"].asInt()).isEqualTo(1)
    }

    @Test
    fun `alice's second win is hers, as black`() {
        val last = payloads.last()

        assertThat(last["f"].asText()).isEqualTo(ROUND_2_FEN)
        assertThat(last["s"].asText()).isEqualTo("FINISH")
        assertThat(last["w"].asText()).isEqualTo("BLACK")
        assertThat(last["ws"].asInt()).isEqualTo(0)
        assertThat(last["bs"].asInt()).isEqualTo(2)
    }

    @Test
    fun `the fixture is written for the client harness`() {
        val out = Path.of("build", "frames", "$GAME_ID.jsonl")

        Files.createDirectories(out.parent)
        Files.writeString(out, frames.joinToString(separator = "\n", postfix = "\n") { it.toJsonLine() })

        assertThat(Files.readAllLines(out).map { RecordedFrame.parse(it) }).isEqualTo(frames)
    }

    private fun JsonNode.isFull() = has("m")

    /** The plies of a round a second apart, each clock charged the way `updatePlayerTimes` charges it. */
    private fun plies(
        round: Int,
        table: String,
        startAt: Long,
    ): List<GameMove> {
        var whiteTime = TIME_MS
        var blackTime = TIME_MS

        return table.lines().mapIndexed { index, line ->
            val (uci, san) = line.split(' ')
            val number = index + 1
            val side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK

            // The clock starts once both have moved; a second spent, the
            // increment earned.
            if (number >= 3) {
                if (side == GameSide.WHITE) whiteTime += INCREMENT_MS - PLY_MS else blackTime += INCREMENT_MS - PLY_MS
            }

            val letter = san.first().takeIf { it.isUpperCase() } ?: 'P'

            GameMove(
                gameId = GAME_ID,
                roundNumber = round,
                number = number,
                game = game,
                fromSquare = uci.substring(0, 2),
                toSquare = uci.substring(2, 4),
                piece = if (side == GameSide.WHITE) letter else letter.lowercaseChar(),
                san = san,
                uci = uci,
                side = side,
                time = startAt + number * PLY_MS,
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
            )
        }
    }

    private fun round(
        number: Int,
        winner: GameSide,
        white: User,
        black: User,
        fen: String,
        endedAt: Long,
    ): GameRound {
        val last = moves.last { it.roundNumber == number }

        return GameRound(game = game, number = number, status = GameStatus.FINISH).also {
            it.winnerSide = winner
            it.conclusionReason = GameConclusionReason.CHECKMATE
            it.fen = fen
            it.endedAt = Instant.ofEpochMilli(endedAt)
            it.whitePlayerTime = last.whitePlayerTime
            it.blackPlayerTime = last.blackPlayerTime
            it.whitePlayerId = white.id
            it.blackPlayerId = black.id
            it.whitePlayerNickname = white.nickname
            it.blackPlayerNickname = black.nickname
        }
    }

    private companion object {
        const val GAME_ID = "seatSwap1"
        const val ALICE = "swap-alice"
        const val BOB = "swap-bob"
        const val TIME_MS = 180_000
        const val INCREMENT_MS = 2_000
        const val PLY_MS = 1_000
        const val STARTED_AT = 1_791_000_000_000L
        const val ROUND_1_ENDED_AT = STARTED_AT + 7 * 1_000 + 1
        const val ROUND_2_STARTED_AT = STARTED_AT + 30_000
        const val ROUND_2_ENDED_AT = ROUND_2_STARTED_AT + 4 * 1_000 + 1

        /** After 4.Qxf7#. */
        const val ROUND_1_FEN = "r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4"

        /** After 2...Qh4#. */
        const val ROUND_2_FEN = "rnb1kbnr/pppp1ppp/8/4p3/6Pq/5P2/PPPPP2P/RNBQKBNR w KQkq - 1 3"
    }
}
