package com.playchess2earn.chess.game

import com.fasterxml.jackson.databind.JsonNode
import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.LobbyMapperImpl
import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.config.JacksonMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserMapperImpl
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Instant

/**
 * The frames the server would have published for a stored game, rebuilt
 * through the real mappers — the fixture source for games played before the
 * recorder existed, and the coverage multiplier for every game in the base.
 *
 * Mappers are the generated implementations, not mocks: a generator that
 * mocked them would prove nothing about what reaches the wire.
 */
class FrameSequenceGeneratorTest {
    private val objectMapper = JacksonMapper().mapper()

    private val gameMapper =
        GameMapperImpl(
            LobbyMapperImpl(UserMapperImpl()),
            GameMoveMapperImpl(),
        )

    private val generator =
        FrameSequenceGenerator(
            gameMapper = gameMapper,
            lichessMapper = object : LichessMapper() {},
            objectMapper = objectMapper,
        )

    private val white = User(id = 1L, email = "u1@example.com", nickname = "u1", roles = listOf(UserRole.USER))
    private val black = User(id = 2L, email = "u2@example.com", nickname = "u2", roles = listOf(UserRole.USER))

    private fun lobby(variant: GameVariant = GameVariant.CLASSIC) =
        LobbyGame(
            id = "g1",
            bet = BigDecimal.ZERO,
            timeLimit = GameTimeLimit.LIMITED,
            time = 180_000,
            timeIncrement = 2_000,
            variant = variant,
            recordable = false,
            side = GameSideSelection.RANDOM,
            creatorNickname = "u1",
            type = GameType.PUBLIC,
            creator = white,
            whitePlayer = white,
            blackPlayer = black,
        )

    /** The stored game as the last round left it. */
    private fun game(
        variant: GameVariant = GameVariant.CLASSIC,
        status: GameStatus,
        winner: GameSide? = null,
        reason: GameConclusionReason? = null,
        rounds: Int = 1,
        whiteScore: Int = 0,
        blackScore: Int = 0,
    ) = Game(
        id = "g1",
        lobby = lobby(variant),
        allMoves = emptyList(),
        timeLimit = GameTimeLimit.LIMITED,
        status = status,
        winnerSide = winner,
        conclusionReason = reason,
        currentRoundNumber = rounds,
        whitePlayerNickname = "u1",
        blackPlayerNickname = "u2",
        whitePlayerScore = whiteScore,
        blackPlayerScore = blackScore,
    )

    /** One ply as the server stores it; times are what the clock read after it. */
    private fun ply(
        game: Game,
        round: Int,
        number: Int,
        uci: String,
        san: String,
        at: Long,
        cp: Int? = null,
    ) = GameMove(
        gameId = "g1",
        roundNumber = round,
        number = number,
        game = game,
        fromSquare = uci.substring(0, 2),
        toSquare = uci.substring(2, 4),
        piece = 'P',
        san = san,
        uci = uci,
        side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK,
        time = at,
        whitePlayerTime = 180_000 - number * 1_000,
        blackPlayerTime = 180_000 - number * 900,
        evaluationCp = cp,
    )

    /** A drop as the move channel stores it: no square it came from, the role in the mover's case. */
    private fun drop(
        game: Game,
        round: Int,
        number: Int,
        uci: String,
        at: Long,
        cp: Int? = null,
    ) = GameMove(
        gameId = "g1",
        roundNumber = round,
        number = number,
        game = game,
        fromSquare = null,
        toSquare = uci.substringAfter('@'),
        piece = if (number % 2 == 1) uci[0] else uci[0].lowercaseChar(),
        isDrop = true,
        san = uci,
        uci = uci,
        side = if (number % 2 == 1) GameSide.WHITE else GameSide.BLACK,
        time = at,
        whitePlayerTime = 180_000 - number * 1_000,
        blackPlayerTime = 180_000 - number * 900,
        evaluationCp = cp,
    )

    private fun round(
        game: Game,
        number: Int,
        status: GameStatus,
        winner: GameSide? = null,
        reason: GameConclusionReason? = null,
        startFen: String? = null,
        endedAt: String = "2026-09-16T15:40:50Z",
    ) = GameRound(game = game, number = number, status = status).also {
        it.winnerSide = winner
        it.conclusionReason = reason
        it.startFen = startFen
        it.endedAt = Instant.parse(endedAt)
    }

    private fun frames(
        game: Game,
        moves: List<GameMove>,
        rounds: List<GameRound>,
    ): List<JsonNode> =
        generator
            .synthesize(game.copy(allMoves = moves), rounds)
            .map { objectMapper.readTree(it.frame) }

    private fun JsonNode.isFull() = has("m")

    @Test
    fun `a resigned round has a start snapshot, a frame per move and the resignation on its own`() {
        val game = game(status = GameStatus.RESIGN, winner = GameSide.BLACK, reason = GameConclusionReason.RESIGNATION, blackScore = 1)
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "e7e5", "e5", at = 2_000),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)))

        assertThat(frames.map { it.isFull() }).containsExactly(true, false, false, false)
        assertThat(frames.map { it["s"].asText() }).containsExactly("START", "START", "PROGRESS", "RESIGN")
        assertThat(frames.drop(1).map { it["lm"]["n"].asInt() }).containsExactly(1, 2, 2)
        // The board is scalachess's, as on the live wire.
        assertThat(frames[2]["f"].asText()).startsWith("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq")
        assertThat(frames[3]["w"].asText()).isEqualTo("BLACK")
        assertThat(frames[3]["cr"].asText()).isEqualTo("RESIGNATION")
        assertThat(frames[3]["bs"].asInt()).isEqualTo(1)
        // The clocks are the stored ones, not wall-clock adjusted.
        assertThat(frames[2]["wt"].asInt()).isEqualTo(178_000)
        assertThat(frames[2]["bt"].asInt()).isEqualTo(178_200)
    }

    @Test
    fun `a checkmate is on the move frame, with no terminal frame after it`() {
        val game = game(status = GameStatus.FINISH, winner = GameSide.BLACK, reason = GameConclusionReason.CHECKMATE, blackScore = 1)
        val moves =
            listOf(
                ply(game, 1, 1, "f2f3", "f3", at = 1_000),
                ply(game, 1, 2, "e7e5", "e5", at = 2_000),
                ply(game, 1, 3, "g2g4", "g4", at = 3_000),
                ply(game, 1, 4, "d8h4", "Qh4#", at = 4_000),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.FINISH, GameSide.BLACK, GameConclusionReason.CHECKMATE)))

        assertThat(frames).hasSize(5)
        assertThat(frames.last()["s"].asText()).isEqualTo("FINISH")
        assertThat(frames.last()["lm"]["s"].asText()).isEqualTo("Qh4#")
        assertThat(frames.last()["cr"].asText()).isEqualTo("CHECKMATE")
    }

    @Test
    fun `a flag drawn for want of mating material ends on a frame of its own, as a flag does`() {
        // The sweep, or a command after the flag, settles it (EG-533): never
        // the move frame.
        val reason = GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL
        val game = game(status = GameStatus.DRAW, reason = reason)
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "e7e5", "e5", at = 2_000),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.DRAW, reason = reason)))

        assertThat(frames.map { it["s"].asText() }).containsExactly("START", "START", "PROGRESS", "DRAW")
        assertThat(frames.last()["cr"].asText()).isEqualTo("TIMEOUT_INSUFFICIENT_MATERIAL")
        assertThat(frames.last().has("w")).isFalse()
    }

    @Test
    fun `a game lost to a lapsed capture ends on a frame of its own, as a disconnect does`() {
        // The capture sweep settles it (EG-639, GR-PRES-17): never the move
        // frame.
        val reason = GameConclusionReason.CAPTURE_LOST
        val game = game(status = GameStatus.FORFEIT, winner = GameSide.BLACK, reason = reason, blackScore = 1)
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "e7e5", "e5", at = 2_000),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.FORFEIT, GameSide.BLACK, reason)))

        assertThat(frames.map { it["s"].asText() }).containsExactly("START", "START", "PROGRESS", "FORFEIT")
        assertThat(frames.last()["cr"].asText()).isEqualTo("CAPTURE_LOST")
        assertThat(frames.last()["w"].asText()).isEqualTo("BLACK")
    }

    @Test
    @GameRule("GR-FRAME-01")
    fun `an evaluation rides on its own frame, repeating the move`() {
        val game = game(status = GameStatus.RESIGN, winner = GameSide.BLACK, reason = GameConclusionReason.RESIGNATION)
        val moves = listOf(ply(game, 1, 1, "e2e4", "e4", at = 1_000, cp = 31))

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)))

        // start, move, its evaluation, resignation
        assertThat(frames).hasSize(4)
        assertThat(frames[1].has("ev")).isFalse()
        assertThat(frames[2]["lm"]["n"].asInt()).isEqualTo(1)
        assertThat(frames[2]["ev"]["cp"].asInt()).isEqualTo(31)
        // The repeat is the whole point: it is what the client must not replay.
        assertThat(frames[2]["lm"]["s"].asText()).isEqualTo(frames[1]["lm"]["s"].asText())
    }

    @Test
    fun `a rematch adds the offer and the confirm, and the next round counts from one`() {
        val game =
            game(status = GameStatus.TIMEOUT, winner = GameSide.BLACK, reason = GameConclusionReason.TIMEOUT, rounds = 2, blackScore = 1)
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "c7c5", "c5", at = 2_000),
                ply(game, 2, 1, "e2e4", "e4", at = 10_000),
            )
        val rounds =
            listOf(
                round(game, 1, GameStatus.DRAW, reason = GameConclusionReason.AGREEMENT, endedAt = "2026-09-16T15:35:43Z"),
                round(game, 2, GameStatus.TIMEOUT, GameSide.BLACK, GameConclusionReason.TIMEOUT),
            )

        val frames = frames(game, moves, rounds)

        val statuses = frames.map { it["s"].asText() }
        assertThat(statuses).containsExactly("START", "START", "PROGRESS", "DRAW", "DRAW", "START", "START", "TIMEOUT")
        // The offer keeps the finished status and raises the flag.
        assertThat(frames[4]["ro"].asBoolean()).isTrue()
        assertThat(frames[4].isFull()).isTrue()
        // The confirm is a fresh board on the next round.
        assertThat(frames[5]["rn"].asInt()).isEqualTo(2)
        assertThat(frames[5]["m"].size()).isEqualTo(0)
        assertThat(frames[5].has("lm")).isFalse()
        assertThat(frames[5].has("cr")).isFalse()
        assertThat(frames[6]["lm"]["n"].asInt()).isEqualTo(1)
        assertThat(frames[6]["rn"].asInt()).isEqualTo(2)
    }

    @Test
    fun `every round is framed with the seats it was played in`() {
        // The rematch swapped the colours (EG-501): the stored game is seated as
        // round 2 was, and round 1 was played the other way round.
        val swapped = lobby().copy(whitePlayer = black, blackPlayer = white)
        val game =
            game(status = GameStatus.RESIGN, winner = GameSide.WHITE, reason = GameConclusionReason.RESIGNATION, rounds = 2)
                .copy(lobby = swapped, whitePlayerNickname = "u2", blackPlayerNickname = "u1")
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 2, 1, "d2d4", "d4", at = 10_000),
            )
        val rounds =
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION, endedAt = "2026-09-16T15:35:43Z")
                    .seated(white, black),
                round(game, 2, GameStatus.RESIGN, GameSide.WHITE, GameConclusionReason.RESIGNATION).seated(black, white),
            )

        val frames = frames(game, moves, rounds)
        val full = frames.filter { it.isFull() }

        // Round 1's start, the offer after it, round 2's start.
        assertThat(full.map { it["wp"].asText() to it["bp"].asText() })
            .containsExactly("u1" to "u2", "u1" to "u2", "u2" to "u1")
        assertThat(full.map { it["l"]["wp"]["n"].asText() }).containsExactly("u1", "u1", "u2")
        // Round 1 went to black, u2, who offered nothing: the loser, u1, did.
        assertThat(full[1]["on"].asText()).isEqualTo("u1")
        // u2's win goes with u2 into the white seat of round 2.
        assertThat(full[2]["ws"].asInt() to full[2]["bs"].asInt()).isEqualTo(1 to 0)
    }

    @Test
    fun `a round a fair-play verdict annulled adds nothing to the score that follows`() {
        // EG-445: u1 won round 1, and a verdict took it out — round 2 opens nil–nil.
        val game =
            game(status = GameStatus.RESIGN, winner = GameSide.WHITE, reason = GameConclusionReason.RESIGNATION, rounds = 2)
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 2, 1, "d2d4", "d4", at = 10_000),
            )
        val rounds =
            listOf(
                round(game, 1, GameStatus.RESIGN, GameSide.WHITE, GameConclusionReason.RESIGNATION, endedAt = "2026-09-16T15:35:43Z")
                    .also { it.annulledByCaseId = 31L },
                round(game, 2, GameStatus.RESIGN, GameSide.WHITE, GameConclusionReason.RESIGNATION),
            )

        val round2Start = frames(game, moves, rounds).filter { it.isFull() }.last()

        assertThat(round2Start["ws"].asInt() to round2Start["bs"].asInt()).isEqualTo(0 to 0)
    }

    private fun GameRound.seated(
        whiteSeat: User,
        blackSeat: User,
    ) = apply {
        whitePlayerId = whiteSeat.id
        blackPlayerId = blackSeat.id
        whitePlayerNickname = whiteSeat.nickname
        blackPlayerNickname = blackSeat.nickname
    }

    @Test
    @GameRule("GR-FRAME-07")
    fun `a Chess960 round replays from the board that was actually played`() {
        val startFen = "bbqnnrkr/pppppppp/8/8/8/8/PPPPPPPP/BBQNNRKR w KQkq - 0 1"
        val game =
            game(
                variant = GameVariant.CHESS_960,
                status = GameStatus.RESIGN,
                winner = GameSide.BLACK,
                reason = GameConclusionReason.RESIGNATION,
            )
        val moves = listOf(ply(game, 1, 1, "e2e4", "e4", at = 1_000))

        val frames =
            frames(
                game,
                moves,
                listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION, startFen = startFen)),
            )

        assertThat(frames[0]["f"].asText()).startsWith("bbqnnrkr/")
        assertThat(frames[1]["f"].asText()).startsWith("bbqnnrkr/pppppppp/8/8/4P3/8/PPPP1PPP/BBQNNRKR b")
        // The full frame names the start too, so a client joining mid-round can
        // rebuild the board the round is actually played on.
        assertThat(frames[0]["sf"].asText()).isEqualTo(startFen)
        assertThat(frames[1].has("sf")).isFalse()
    }

    @Test
    fun `a classic round's start snapshot names the standard start`() {
        val game = game(status = GameStatus.RESIGN, winner = GameSide.BLACK, reason = GameConclusionReason.RESIGNATION)
        val moves = listOf(ply(game, 1, 1, "e2e4", "e4", at = 1_000))

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)))

        assertThat(frames[0]["sf"].asText()).startsWith("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w")
    }

    @Test
    fun `a crazyhouse round replays its drops, white's and black's`() {
        val game =
            game(
                variant = GameVariant.CRAZY_HOUSE,
                status = GameStatus.RESIGN,
                winner = GameSide.WHITE,
                reason = GameConclusionReason.RESIGNATION,
            )
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "d7d5", "d5", at = 2_000),
                ply(game, 1, 3, "e4d5", "exd5", at = 3_000),
                ply(game, 1, 4, "d8d5", "Qxd5", at = 4_000),
                drop(game, 1, 5, "P@e3", at = 5_000),
                drop(game, 1, 6, "P@e4", at = 6_000),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.RESIGN, GameSide.WHITE, GameConclusionReason.RESIGNATION)))

        // Both hands empty again: each side's pawn is back on the board.
        assertThat(frames[6]["f"].asText()).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/4p3/4P3/PPPP1PPP/RNBQKBNR/ w KQkq - 0 4")
        assertThat(frames[5]["f"].asText()).isEqualTo("rnb1kbnr/ppp1pppp/8/3q4/8/4P3/PPPP1PPP/RNBQKBNR/p b KQkq - 0 3")
    }

    @Test
    @GameRule("GR-DROP-04")
    fun `every frame after a drop repeats it under the drop's own ply number`() {
        val game =
            game(
                variant = GameVariant.CRAZY_HOUSE,
                status = GameStatus.RESIGN,
                winner = GameSide.BLACK,
                reason = GameConclusionReason.RESIGNATION,
                blackScore = 1,
            )
        val moves =
            listOf(
                ply(game, 1, 1, "e2e4", "e4", at = 1_000),
                ply(game, 1, 2, "d7d5", "d5", at = 2_000),
                ply(game, 1, 3, "e4d5", "exd5", at = 3_000),
                ply(game, 1, 4, "d8d5", "Qxd5", at = 4_000),
                drop(game, 1, 5, "P@e3", at = 5_000, cp = -40),
            )

        val frames = frames(game, moves, listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)))

        // The drop's own frame, its evaluation and the resignation: each says
        // which ply it repeats, so a board that holds it plays nothing more.
        val carryingTheDrop = frames.filter { it["lm"]?.get("n")?.asInt() == 5 }

        assertThat(carryingTheDrop).hasSize(3)
        assertThat(carryingTheDrop.map { it["lm"]["u"].asText() }).containsOnly("P@e3")
        assertThat(carryingTheDrop.map { it["lm"]["d"].asBoolean() }).containsOnly(true)
        assertThat(carryingTheDrop.map { it["lm"].has("f") }).containsOnly(false)
        assertThat(carryingTheDrop[1]["ev"]["cp"].asInt()).isEqualTo(-40)
    }

    @Test
    fun `a move that does not replay refuses the whole sequence`() {
        val game = game(status = GameStatus.RESIGN, winner = GameSide.BLACK, reason = GameConclusionReason.RESIGNATION)
        val moves = listOf(ply(game, 1, 1, "e2e5", "e5", at = 1_000))

        assertThatThrownBy {
            frames(
                game,
                moves,
                listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)),
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("e2e5")
    }

    @Test
    fun `every line carries the game topic and a timestamp from the record`() {
        val game = game(status = GameStatus.RESIGN, winner = GameSide.BLACK, reason = GameConclusionReason.RESIGNATION)
        val moves = listOf(ply(game, 1, 1, "e2e4", "e4", at = 1_000))

        val recorded =
            generator.synthesize(
                game.copy(allMoves = moves),
                listOf(round(game, 1, GameStatus.RESIGN, GameSide.BLACK, GameConclusionReason.RESIGNATION)),
            )

        assertThat(recorded.map { it.dest }).containsOnly("/topic/game/g1")
        assertThat(recorded.map { it.node }).containsOnlyNulls()
        assertThat(recorded.map { it.t }).isSorted()
        assertThat(recorded[1].t).isEqualTo(1_000)
    }
}
