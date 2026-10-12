package com.playchess2earn.chess.game

import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import com.playchess2earn.chess.shared.chess.GameSideSelection
import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.chess.GameVariant
import java.math.BigDecimal
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Date

/**
 * The tag roster, which is where every judgement in this feature lives.
 *
 * A PGN is read by machines that believe it. Anything written here is asserted
 * as fact about a game somebody played, so the interesting tests are as much
 * about what is left out as what is put in.
 */
class PgnWriterTest {
    private val creator = User(id = 1L, email = "w@example.com", nickname = "winged004", roles = listOf(UserRole.USER))

    private fun game(
        variant: GameVariant = GameVariant.CLASSIC,
        timeLimit: GameTimeLimit = GameTimeLimit.LIMITED,
        baseMs: Int = 300_000,
        incrementMs: Int = 8_000,
    ): Game {
        val lobby =
            LobbyGame(
                id = "g42",
                bet = BigDecimal.ZERO,
                time = baseMs,
                timeIncrement = incrementMs,
                timeLimit = timeLimit,
                variant = variant,
                recordable = false,
                side = GameSideSelection.RANDOM,
                creatorNickname = "winged004",
                type = GameType.PUBLIC,
                creator = creator,
            )

        return Game(
            id = "g42",
            lobby = lobby,
            allMoves = emptyList(),
            timeLimit = timeLimit,
            status = GameStatus.FINISH,
            whitePlayerNickname = "winged004",
            blackPlayerNickname = "susanin",
        ).apply { createdAt = Date.from(Instant.parse("2026-06-10T18:42:00Z")) }
    }

    private fun round(
        game: Game,
        number: Int = 1,
        sans: String? = "e4 e5 Nf3",
        status: GameStatus = GameStatus.FINISH,
        winner: GameSide? = GameSide.WHITE,
        startFen: String? = null,
    ) = GameRound(
        gameId = game.id,
        number = number,
        game = game,
        sans = sans,
        halfMoves = 3,
        status = status,
        winnerSide = winner,
        startFen = startFen,
    ).apply { endedAt = Instant.parse("2026-06-10T19:07:11Z") }

    private fun tags(pgn: String): Map<String, String> =
        Regex("""\[(\w+) "(.*)"]""")
            .findAll(pgn.substringBefore("\n\n"))
            .associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun `a finished game carries the roster a reader expects`() {
        val g = game()
        val pgn = PgnWriter.write(g, round(g))!!

        assertThat(tags(pgn))
            .containsEntry("Site", "https://playchess2earn.com/g42")
            .containsEntry("Round", "1")
            .containsEntry("White", "winged004")
            .containsEntry("Black", "susanin")
            .containsEntry("Result", "1-0")
            .containsEntry("UTCDate", "2026.06.10")
            .containsEntry("UTCTime", "19:07:11")
            .containsEntry("PlyCount", "3")
            .containsEntry("Termination", "Normal")

        assertThat(pgn).endsWith("e4 e5 Nf3 1-0\n")
    }

    @Test
    fun `the time control is in seconds, because the columns are not`() {
        val g = game(baseMs = 300_000, incrementMs = 8_000)

        assertThat(tags(PgnWriter.write(g, round(g))!!)).containsEntry("TimeControl", "300+8")
    }

    @Test
    fun `a game with no clock says so rather than claiming zero`() {
        val g = game(timeLimit = GameTimeLimit.UNLIMITED)

        assertThat(tags(PgnWriter.write(g, round(g))!!)).containsEntry("TimeControl", "-")
    }

    @Test
    fun `a standard game carries no Variant tag at all`() {
        // Absent is what "standard" means in PGN. Writing it would be noise.
        val g = game()

        assertThat(tags(PgnWriter.write(g, round(g))!!)).doesNotContainKey("Variant")
    }

    @Test
    fun `every other variant is named, and spelled the way a reader parses it`() {
        val expected =
            mapOf(
                GameVariant.CRAZY_HOUSE to "Crazyhouse",
                GameVariant.CHESS_960 to "Chess960",
                GameVariant.KING_OF_HILL to "King of the Hill",
                GameVariant.THREE_CHECK to "Three-check",
                GameVariant.ANTICHESS to "Antichess",
                GameVariant.ATOMIC to "Atomic",
                GameVariant.HORDE to "Horde",
                GameVariant.RACING_KINGS to "Racing Kings",
            )

        for ((variant, tag) in expected) {
            val g = game(variant = variant)

            assertThat(tags(PgnWriter.write(g, round(g))!!))
                .withFailMessage("%s must be tagged %s", variant, tag)
                .containsEntry("Variant", tag)
        }
    }

    @Test
    fun `a draw and a black win read as themselves`() {
        val g = game()

        assertThat(tags(PgnWriter.write(g, round(g, status = GameStatus.DRAW, winner = null))!!))
            .containsEntry("Result", "1/2-1/2")

        assertThat(tags(PgnWriter.write(g, round(g, winner = GameSide.BLACK))!!))
            .containsEntry("Result", "0-1")
    }

    @Test
    fun `a game still being played exports with no result rather than a wrong one`() {
        val g = game()
        val pgn = PgnWriter.write(g, round(g, status = GameStatus.START, winner = null))!!

        assertThat(tags(pgn))
            .containsEntry("Result", "*")
            .doesNotContainKey("Termination")
    }

    @Test
    fun `a timeout is termination, not a result of its own`() {
        val g = game()

        assertThat(tags(PgnWriter.write(g, round(g, status = GameStatus.TIMEOUT))!!))
            .containsEntry("Termination", "Time forfeit")
            .containsEntry("Result", "1-0")
    }

    @Test
    fun `a flag against a side that cannot mate is a draw that still ended on time`() {
        // As lichess writes it (EG-533): the result is the draw, the
        // termination is the flag.
        val g = game()
        val round =
            round(g, status = GameStatus.DRAW, winner = null).apply {
                conclusionReason = GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL
            }

        assertThat(tags(PgnWriter.write(g, round)!!))
            .containsEntry("Result", "1/2-1/2")
            .containsEntry("Termination", "Time forfeit")
    }

    @Test
    fun `ratings are omitted, never guessed`() {
        // The only rating available is today's, and a PGN Elo means the rating
        // at the time — the one place a chess database will believe a wrong
        // number without question.
        val g = game()

        assertThat(tags(PgnWriter.write(g, round(g))!!))
            .doesNotContainKey("WhiteElo")
            .doesNotContainKey("BlackElo")
    }

    @Test
    fun `a crazyhouse drop survives verbatim`() {
        // scalachess writes drops as SAN (`P@e4`), which is self-describing and
        // valid PGN. Nothing here needs to understand it.
        val g = game(variant = GameVariant.CRAZY_HOUSE)
        val pgn = PgnWriter.write(g, round(g, sans = "e4 e5 Nf3 Nc6 P@e4"))!!

        assertThat(pgn).contains("e4 e5 Nf3 Nc6 P@e4 1-0")
    }

    @Test
    fun `a chess960 round with a recorded start position can be replayed`() {
        val g = game(variant = GameVariant.CHESS_960)
        val fen = "bqnbnrkr/pppppppp/8/8/8/8/PPPPPPPP/BQNBNRKR w KQkq - 0 1"

        assertThat(tags(PgnWriter.write(g, round(g, startFen = fen))!!))
            .containsEntry("Variant", "Chess960")
            .containsEntry("SetUp", "1")
            .containsEntry("FEN", fen)
    }

    @Test
    fun `a chess960 round from before the column carries the variant and no FEN`() {
        // The documented limitation, pinned so it stays a decision. The shuffled
        // back rank was never stored and cannot be recovered from the moves, so
        // the export says which variant it is and declines to invent where it
        // started. Every game played before `start_fen` is in this state.
        val g = game(variant = GameVariant.CHESS_960)

        assertThat(tags(PgnWriter.write(g, round(g, startFen = null))!!))
            .containsEntry("Variant", "Chess960")
            .doesNotContainKey("FEN")
            .doesNotContainKey("SetUp")
    }

    @Test
    fun `a round nobody played is skipped, not written empty`() {
        val g = game()

        assertThat(PgnWriter.write(g, round(g, sans = null))).isNull()
        assertThat(PgnWriter.write(g, round(g, sans = "   "))).isNull()
    }

    @Test
    fun `a rematch series is one block per round, with its own result`() {
        // `GameHistoryDto` collapses a series to the last round's result. The
        // export does not: `Round` is the tag PGN has for exactly this.
        val g = game()

        val pgn =
            PgnWriter.writeAll(
                listOf(
                    g to round(g, number = 1, winner = GameSide.WHITE),
                    g to round(g, number = 2, sans = "d4 d5", winner = GameSide.BLACK),
                    g to round(g, number = 3, sans = null),
                ),
            )

        assertThat(pgn).contains("[Round \"1\"]").contains("[Round \"2\"]")
        assertThat(pgn).doesNotContain("[Round \"3\"]")
        assertThat(pgn).contains("d4 d5 0-1")
    }

    @Test
    fun `a round names the players who sat in it, whatever the game says now`() {
        // The rematch swapped the colours (EG-501): the game's row has susanin
        // white for round 2, and round 1 was played the other way round.
        val g = game().copy(whitePlayerNickname = "susanin", blackPlayerNickname = "winged004")
        val round1 =
            round(g, number = 1).apply {
                whitePlayerNickname = "winged004"
                blackPlayerNickname = "susanin"
            }

        val tags = tags(PgnWriter.write(g, round1)!!)

        assertThat(tags).containsEntry("White", "winged004").containsEntry("Black", "susanin")
    }
}
