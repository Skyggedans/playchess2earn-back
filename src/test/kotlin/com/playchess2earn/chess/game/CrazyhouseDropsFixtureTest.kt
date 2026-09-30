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
 * The frames of a crazyhouse series with drops, for the client's replay
 * harness (`test/fixtures/frames/` in the front repo).
 *
 * No such game has been played yet — the server played no drop before
 * EG-464 — so the sequence is synthesized, through the real mappers, from a
 * record built to hold what the client must get right: drops by both sides,
 * a pawn dropped with check that promotes and is taken back into the hand
 * as a pawn, a check answered by a drop, and in the rematch a mate by drop
 * on a board whose hands start empty again. Every ply is replayed by the
 * wrapper that plays live games; a record it refused would not be written.
 */
class CrazyhouseDropsFixtureTest {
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

    private val white = User(id = 1L, email = "white@fixture.invalid", nickname = "zh-white", roles = listOf(UserRole.USER), rating = 1500)
    private val black = User(id = 2L, email = "black@fixture.invalid", nickname = "zh-black", roles = listOf(UserRole.USER), rating = 1500)

    private val lobby =
        LobbyGame(
            id = GAME_ID,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.LIMITED,
            time = TIME_MS,
            timeIncrement = INCREMENT_MS,
            variant = GameVariant.CRAZY_HOUSE,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = black.nickname,
            acceptedNickname = white.nickname,
            status = LobbyGameStatus.ACCEPTED,
            type = GameType.PUBLIC,
            creator = black,
            whitePlayer = white,
            blackPlayer = black,
        ).also { it.createdAt = Date.from(Instant.ofEpochMilli(STARTED_AT)) }

    private val game =
        Game(
            id = GAME_ID,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.FINISH,
            winnerSide = GameSide.WHITE,
            conclusionReason = GameConclusionReason.CHECKMATE,
            currentRoundNumber = 2,
            whitePlayerNickname = white.nickname,
            blackPlayerNickname = black.nickname,
            whitePlayerScore = 1,
            blackPlayerScore = 1,
        )

    /**
     * `uci san cp`, one ply a line. Round 1: 3.P@d7+ Kd8 4.dxc8=Q+ Kxc8 puts
     * the promoted queen in black's hand as a pawn, and 5.B@e6+ is answered
     * by 5…P@d7; white then resigns. Round 2: 4.P@f7#.
     */
    private val round1Plies =
        """
        e2e4 e4 30
        d7d5 d5 25
        e4d5 exd5 40
        d8d5 Qxd5 35
        P@d7 P@d7+ 120
        e8d8 Kd8 150
        d7c8q dxc8=Q+ 200
        d8c8 Kxc8 -300
        B@e6 B@e6+ -250
        P@d7 P@d7 -400
        """.trimIndent()

    private val round2Plies =
        """
        e2e4 e4 30
        f7f5 f5 90
        e4f5 exf5 120
        a7a6 a6 150
        f1c4 Bc4 400
        b7b6 b6 900
        P@f7 P@f7#
        """.trimIndent()

    private val moves = plies(1, round1Plies, startAt = STARTED_AT) + plies(2, round2Plies, startAt = ROUND_2_STARTED_AT)

    private val rounds =
        listOf(
            round(1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION, ROUND_1_FEN, endedAt = ROUND_1_ENDED_AT),
            round(2, GameStatus.FINISH, GameSide.WHITE, GameConclusionReason.CHECKMATE, ROUND_2_FEN, endedAt = ROUND_2_ENDED_AT),
        )

    private val frames = generator.synthesize(game.copy(allMoves = moves), rounds)
    private val payloads = frames.map { objectMapper.readTree(it.frame) }

    @Test
    fun `both rounds end where the rules put them, hands and all`() {
        val round1Last = payloads.last { it["rn"].asInt() == 1 && it.has("lm") }
        val round2Last = payloads.last()

        assertThat(round1Last["f"].asText()).isEqualTo(ROUND_1_FEN)
        assertThat(round1Last["s"].asText()).isEqualTo("RESIGN")
        assertThat(round2Last["f"].asText()).isEqualTo(ROUND_2_FEN)
        assertThat(round2Last["s"].asText()).isEqualTo("FINISH")
        assertThat(round2Last["cr"].asText()).isEqualTo("CHECKMATE")
        assertThat(round2Last["ws"].asInt()).isEqualTo(1)
        assertThat(round2Last["bs"].asInt()).isEqualTo(1)
    }

    @Test
    fun `the promoted queen goes back into black's hand as a pawn`() {
        val afterKxc8 = payloads.first { it["rn"].asInt() == 1 && it["lm"]?.get("n")?.asInt() == 8 }

        assertThat(afterKxc8["f"].asText()).isEqualTo("rnk2bnr/ppp1pppp/8/3q4/8/8/PPPP1PPP/RNBQKBNR/Bpp w KQ - 0 5")
    }

    @Test
    fun `every frame that carries a drop carries it as scalachess wrote it`() {
        val drops = payloads.mapNotNull { it["lm"] }.filter { it["u"].asText().contains('@') }

        assertThat(drops).isNotEmpty
        drops.forEach { drop ->
            assertThat(drop.has("f")).isFalse()
            assertThat(drop["d"].asBoolean()).isTrue()
            assertThat(drop["t"].asText()).isEqualTo(drop["u"].asText().substringAfter('@'))
            assertThat(drop["s"].asText()).startsWith(drop["u"].asText())
        }
    }

    @Test
    fun `the rematch starts on empty hands`() {
        val round2Start = payloads.first { it["rn"].asInt() == 2 && it.isFull() && it["m"].size() == 0 && it["s"].asText() == "START" }

        assertThat(round2Start["f"].asText()).isEqualTo("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR/ w KQkq - 0 1")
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
            val fields = line.split(' ')
            val (uci, san) = fields
            val number = index + 1
            val side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK
            val isDrop = uci.contains('@')

            // The clock starts once both have moved; a second spent, the
            // increment earned.
            if (number >= 3) {
                if (side == GameSide.WHITE) whiteTime += INCREMENT_MS - PLY_MS else blackTime += INCREMENT_MS - PLY_MS
            }

            GameMove(
                gameId = GAME_ID,
                roundNumber = round,
                number = number,
                game = game,
                fromSquare = if (isDrop) null else uci.substring(0, 2),
                toSquare = if (isDrop) uci.substringAfter('@') else uci.substring(2, 4),
                piece = piece(uci, san, side),
                isDrop = if (isDrop) true else null,
                san = san,
                uci = uci,
                side = side,
                time = startAt + number * PLY_MS,
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
                evaluationCp = fields.getOrNull(2)?.toInt(),
                evaluationDepth = fields.getOrNull(2)?.let { 12 },
                evaluationEngine = fields.getOrNull(2)?.let { ENGINE },
            )
        }
    }

    /** The mover's piece, in the mover's letter case, as `persistMove` stores it. */
    private fun piece(
        uci: String,
        san: String,
        side: GameSide,
    ): Char {
        val letter = if (uci.contains('@')) uci.first() else san.first().takeIf { it.isUpperCase() } ?: 'P'

        return if (side == GameSide.WHITE) letter else letter.lowercaseChar()
    }

    private fun round(
        number: Int,
        status: GameStatus,
        winner: GameSide,
        reason: GameConclusionReason,
        fen: String,
        endedAt: Long,
    ): GameRound {
        val last = moves.last { it.roundNumber == number }

        return GameRound(game = game, number = number, status = status).also {
            it.winnerSide = winner
            it.conclusionReason = reason
            it.fen = fen
            it.endedAt = Instant.ofEpochMilli(endedAt)
            it.whitePlayerTime = last.whitePlayerTime
            it.blackPlayerTime = last.blackPlayerTime
        }
    }

    private companion object {
        const val GAME_ID = "zhDrops1"
        const val TIME_MS = 180_000
        const val INCREMENT_MS = 2_000
        const val PLY_MS = 1_000
        const val ENGINE = "Fairy-Stockfish 14 LB"
        const val STARTED_AT = 1_790_000_000_000L
        const val ROUND_1_ENDED_AT = STARTED_AT + 15_000
        const val ROUND_2_STARTED_AT = STARTED_AT + 30_000
        const val ROUND_2_ENDED_AT = ROUND_2_STARTED_AT + 7 * 1_000 + 1

        /** After 5…P@d7: black holds the other pawn, white nothing. */
        const val ROUND_1_FEN = "rnk2bnr/pppppppp/4B3/3q4/8/8/PPPP1PPP/RNBQKBNR/p w KQ - 0 6"

        /** After 4.P@f7#. */
        const val ROUND_2_FEN = "rnbqkbnr/2pppPpp/pp6/5P2/2B5/8/PPPP1PPP/RNBQK1NR/ b KQkq - 0 4"
    }
}
