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
 * The game of 2026-09-16 whose white board locked up after 18…Qxf3+: the
 * evaluation frame repeated `lm`, the client replayed it, and a phantom
 * 19.Qxf3 left white without a legal move until the clock ran out.
 *
 * It was played before the recorder existed, so the frames are synthesized
 * from what `GET /game/9je9uqI5` and `/rounds` returned (moves, timestamps,
 * evaluations, the final clocks) through the real mappers, and written to
 * `build/frames/9je9uqI5.jsonl` for the client's replay harness
 * (`test/fixtures/frames/` in the front repo). The assertions pin the
 * sequence to the facts the production API reported — a fixture that drifts
 * from the incident is not the incident.
 *
 * Per-move clocks are not exposed by the API; they are recomputed the way
 * `GameService.updatePlayerTimes` does (elapsed since the previous ply, plus
 * the increment, from the third ply on) and land on the stored final values,
 * which is the check that the recomputation is right.
 */
class Game9je9uqI5FixtureTest {
    private val objectMapper = JacksonMapper().mapper()

    private val gameMapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()).also {
                ReflectionTestUtils.setField(it, "registry", mock(SimpUserRegistry::class.java))
            },
            GameMoveMapperImpl(),
        ).also {
            // `dg`/`rkb` on the wire come from these; production ran the defaults.
            ReflectionTestUtils.setField(it, "frameSettings", GameFrameSettings(MoneyProperties(), GameDisconnectProperties()))
        }

    private val generator =
        FrameSequenceGenerator(
            gameMapper = gameMapper,
            lichessMapper = object : LichessMapper() {},
            objectMapper = objectMapper,
        )

    // Public profile fields only — no names, e-mails or avatars in a fixture.
    private val white =
        User(
            id = 1L,
            email = "white@fixture.invalid",
            nickname = "A K",
            roles = listOf(UserRole.USER),
            country = "UA",
            bio = "Developer",
            rating = 1318,
        )
    private val black = User(id = 52L, email = "black@fixture.invalid", nickname = "Moykin", roles = listOf(UserRole.USER), rating = 1726)

    private val lobby =
        LobbyGame(
            id = GAME_ID,
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.LIMITED,
            time = TIME_MS,
            timeIncrement = INCREMENT_MS,
            variant = GameVariant.CLASSIC,
            recordable = true,
            side = GameSideSelection.RANDOM,
            ratingRangeMin = -250,
            ratingRangeMax = 250,
            creatorNickname = black.nickname,
            acceptedNickname = white.nickname,
            status = LobbyGameStatus.ACCEPTED,
            type = GameType.PUBLIC,
            creator = black,
            whitePlayer = white,
            blackPlayer = black,
        ).also { it.createdAt = Date.from(Instant.parse("2026-09-16T15:32:06.118Z")) }

    private val game =
        Game(
            id = GAME_ID,
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = GameTimeLimit.LIMITED,
            status = GameStatus.TIMEOUT,
            winnerSide = GameSide.BLACK,
            conclusionReason = GameConclusionReason.TIMEOUT,
            currentRoundNumber = 2,
            whitePlayerNickname = white.nickname,
            blackPlayerNickname = black.nickname,
            whitePlayerScore = 0,
            blackPlayerScore = 1,
        )

    /** `uci san time cp depth bestMove`, as `/rounds` listed them. */
    private val round1Plies =
        """
        e2e4 e4 1789572905781 -88 12 e7e5
        c7c5 c5 1789572905976 37 12 g1f3
        d2d4 d4 1789572911837 -7 14 c5d4
        """.trimIndent()

    private val round2Plies =
        """
        e2e4 e4 1789573020944 -100 12 e7e5
        d7d5 d5 1789573023632 61 13 e4d5
        e4d5 exd5 1789573027185 -85 12 d8d5
        d8d5 Qxd5 1789573028602 115 13 b1c3
        f2f4 f4 1789573031659 7 12 b8c6
        c8f5 Bf5 1789573037141 -23 13 b1c3
        f1e2 Be2 1789573045003 214 14 d5g2
        g8f6 Nf6 1789573047098 8 12 b1c3
        g2g3 g3 1789573050727 1225 16 d5h1
        f6e4 Ne4 1789573052340 0 13 e2f3
        d2d3 d3 1789573058654 213 14 e4f2
        d5a5 Qa5+ 1789573065986 22 13 c2c3
        e1f1 Kf1 1789573068876 37 12 e4d6
        e4g3 Nxg3+ 1789573072265 384 12 h2g3
        f1g2 Kg2 1789573077168 384 14 g3h1
        a5d5 Qd5+ 1789573081542 387 15 e2f3
        e2f3 Bf3 1789573090773 -412 12 g3e4
        d5f3 Qxf3+ 1789573095333 907 17 d1f3
        """.trimIndent()

    private val moves = plies(1, round1Plies) + plies(2, round2Plies)

    private val rounds =
        listOf(
            round(
                number = 1,
                status = GameStatus.DRAW,
                reason = GameConclusionReason.AGREEMENT,
                fen = ROUND_1_FEN,
                startedAt = 1789572774430,
                endedAt = ROUND_1_ENDED_AT,
            ),
            round(
                number = 2,
                status = GameStatus.TIMEOUT,
                winner = GameSide.BLACK,
                reason = GameConclusionReason.TIMEOUT,
                fen = ROUND_2_FEN,
                startedAt = 1789573014089,
                endedAt = ROUND_2_ENDED_AT,
            ),
        )

    private val frames = generator.synthesize(game.copy(allMoves = moves), rounds)
    private val payloads = frames.map { objectMapper.readTree(it.frame) }

    @Test
    fun `the clocks recomputed from the timestamps land on the values the API reported`() {
        val lastPly = moves.last { it.roundNumber == 2 }

        assertThat(lastPly.blackPlayerTime).isEqualTo(FINAL_BLACK_TIME_MS)
        assertThat(rounds[1].whitePlayerTime).isZero()
    }

    @Test
    fun `the replayed boards end where production's did`() {
        val round1Last = payloads.last { it["rn"].asInt() == 1 && it.has("lm") }
        val round2Last = payloads.last { it.has("lm") }

        assertThat(round1Last["f"].asText()).isEqualTo(ROUND_1_FEN)
        assertThat(round2Last["f"].asText()).isEqualTo(ROUND_2_FEN)
    }

    @Test
    fun `the evaluation frame after Qxf3+ repeats the move with white to move and the game running`() {
        val afterQxf3 = payloads.filter { it["rn"].asInt() == 2 && it["lm"]?.get("n")?.asInt() == 18 }

        assertThat(afterQxf3).hasSize(3)
        assertThat(afterQxf3.map { it["s"].asText() }).containsExactly("PROGRESS", "PROGRESS", "TIMEOUT")
        assertThat(afterQxf3[1]["lm"]["s"].asText()).isEqualTo("Qxf3+")
        assertThat(afterQxf3[1]["c"].asText()).isEqualTo("WHITE")
        assertThat(afterQxf3[1]["ev"]["cp"].asInt()).isEqualTo(907)
        assertThat(afterQxf3[2]["w"].asText()).isEqualTo("BLACK")
        assertThat(afterQxf3[2]["bt"].asInt()).isEqualTo(FINAL_BLACK_TIME_MS)
        assertThat(afterQxf3[2]["wt"].asInt()).isZero()
    }

    @Test
    fun `the sequence is two rounds with the rematch between them`() {
        val statuses = payloads.map { it["s"].asText() }

        assertThat(payloads).hasSize(1 + 3 * 2 + 1 + 1 + 1 + 18 * 2 + 1)
        assertThat(statuses.first()).isEqualTo("START")
        assertThat(statuses.indexOf("DRAW")).isEqualTo(7)
        assertThat(payloads[8]["ro"].asBoolean()).isTrue()
        assertThat(payloads[9]["rn"].asInt()).isEqualTo(2)
        assertThat(payloads[9]["m"].size()).isZero()
        assertThat(payloads[9]["bs"].asInt()).isEqualTo(0)
        assertThat(statuses.last()).isEqualTo("TIMEOUT")
        assertThat(payloads.last()["ws"].asInt()).isEqualTo(0)
        assertThat(payloads.last()["bs"].asInt()).isEqualTo(1)
        assertThat(payloads.last()["dg"].asLong()).isEqualTo(60)
        assertThat(payloads.last()["rkb"].asInt()).isEqualTo(500)
    }

    @Test
    fun `the fixture carries no profile data beyond nicknames`() {
        val text = frames.joinToString("\n") { it.toJsonLine() }

        assertThat(text).doesNotContain("@", "\"f\":\"Andrii", "\"l\":\"Klaptsov", "googleusercontent")
    }

    @Test
    fun `the fixture is written for the client harness`() {
        val out = Path.of("build", "frames", "$GAME_ID.jsonl")

        Files.createDirectories(out.parent)
        Files.writeString(out, frames.joinToString(separator = "\n", postfix = "\n") { it.toJsonLine() })

        assertThat(Files.readAllLines(out).map { RecordedFrame.parse(it) }).isEqualTo(frames)
    }

    private fun plies(
        round: Int,
        table: String,
    ): List<GameMove> {
        var whiteTime = TIME_MS
        var blackTime = TIME_MS
        var previousAt: Long? = null

        return table.lines().mapIndexed { index, line ->
            val (uci, san, at, cp, depth, bestMove) = line.split(' ')
            val number = index + 1
            val side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK
            val time = at.toLong()

            // The clock starts once both have moved: `updatePlayerTimes` only
            // charges a ply when two are already on the board.
            if (number >= 3) {
                val spent = (time - previousAt!!).toInt() - INCREMENT_MS

                if (side == GameSide.WHITE) whiteTime -= spent else blackTime -= spent
            }

            previousAt = time

            GameMove(
                gameId = GAME_ID,
                roundNumber = round,
                number = number,
                game = game,
                fromSquare = uci.substring(0, 2),
                toSquare = uci.substring(2, 4),
                piece = piece(san),
                san = san,
                uci = uci,
                side = side,
                time = time,
                whitePlayerTime = whiteTime,
                blackPlayerTime = blackTime,
            ).also {
                it.evaluationCp = cp.toInt()
                it.evaluationDepth = depth.toInt()
                it.evaluationBestMove = bestMove
                it.evaluationEngine = ENGINE
            }
        }
    }

    private fun piece(san: String): Char = san.first().takeIf { it.isUpperCase() } ?: 'P'

    private fun round(
        number: Int,
        status: GameStatus,
        winner: GameSide? = null,
        reason: GameConclusionReason,
        fen: String,
        startedAt: Long,
        endedAt: Long,
    ): GameRound {
        val last = moves.last { it.roundNumber == number }
        // The side to move at the end paid for the wait until the ending.
        val waited = (endedAt - last.time).toInt()
        val whiteToMove = last.side == GameSide.BLACK

        return GameRound(game = game, number = number, status = status).also {
            it.winnerSide = winner
            it.conclusionReason = reason
            it.fen = fen
            it.recordingStartedAt = Instant.ofEpochMilli(startedAt)
            it.endedAt = Instant.ofEpochMilli(endedAt)
            it.whitePlayerTime = if (whiteToMove) maxOf(0, last.whitePlayerTime - waited) else last.whitePlayerTime
            it.blackPlayerTime = if (whiteToMove) last.blackPlayerTime else maxOf(0, last.blackPlayerTime - waited)
        }
    }

    private operator fun List<String>.component6(): String = this[5]

    private companion object {
        const val GAME_ID = "9je9uqI5"
        const val TIME_MS = 180_000
        const val INCREMENT_MS = 2_000
        const val ENGINE = "Fairy-Stockfish 14 LB"
        const val ROUND_1_FEN = "rnbqkbnr/pp1ppppp/8/2p5/3PP3/8/PPP2PPP/RNBQKBNR b KQkq - 0 2"
        const val ROUND_2_FEN = "rn2kb1r/ppp1pppp/8/5b2/5P2/3P1qn1/PPP3KP/RNBQ2NR w kq - 0 10"
        const val ROUND_1_ENDED_AT = 1789572943460L
        const val ROUND_2_ENDED_AT = 1789573250789L

        /** `bt` of the final frame as `GET /game/9je9uqI5` reported it. */
        const val FINAL_BLACK_TIME_MS = 165_738
    }
}
