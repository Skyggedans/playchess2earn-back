package com.playchess2earn.chess.game

import com.playchess2earn.chess.shared.chess.GameTimeLimit
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.SpeedClassifier
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

/**
 * One round of one game, as PGN.
 *
 * Pure — no Spring, no repository — so the tag roster can be tested without a
 * context, which is where the interesting decisions are.
 *
 * A **round**, not a game: a rematch series shares one `games` row and one
 * `GameHistoryDto`, which collapses it to the last round's result. `Round` is
 * exactly the tag PGN has for this, so a series exports as N blocks with their
 * own dates and results rather than one block that quietly drops the rest.
 */
object PgnWriter {
    private const val SITE = "https://playchess2earn.com"

    /**
     * The block for one round, or null when there is nothing to write.
     *
     * Null for a round with no moves — a rematch offered and accepted and then
     * abandoned before anybody played. A header over an empty movetext is legal
     * PGN and pure noise in a history file.
     */
    fun write(
        game: Game,
        round: GameRound,
    ): String? {
        val moves = round.sans?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        val speed = SpeedClassifier.classify(game.lobby.timeLimit, game.lobby.time, game.lobby.timeIncrement)
        val playedAt = round.endedAt?.let { Date.from(it) } ?: game.createdAt
        val tags = linkedMapOf<String, String>()

        tags["Event"] = "PlayChess2Earn ${speed.name.lowercase().replaceFirstChar { it.uppercase() }} game"
        tags["Site"] = "$SITE/${game.id}"
        tags["Date"] = playedAt?.let { format(it, "yyyy.MM.dd") } ?: "????.??.??"
        tags["Round"] = round.number.toString()
        // The round's own players: every rematch swaps the colours (EG-501).
        tags["White"] = round.seats.whiteNickname ?: "?"
        tags["Black"] = round.seats.blackNickname ?: "?"
        tags["Result"] = result(round)

        // Absent means standard, so writing "Standard" would be noise. The
        // spellings are the ones `dartchess` parses — the tightest available
        // definition of "readable elsewhere", since our own analysis board uses
        // it to read what we write.
        variantTag(game.lobby.variant)?.let { tags["Variant"] = it }

        // PGN counts this field in seconds; the columns hold milliseconds.
        tags["TimeControl"] =
            if (game.lobby.timeLimit == GameTimeLimit.UNLIMITED) {
                "-"
            } else {
                "${game.lobby.time / 1000}+${game.lobby.timeIncrement / 1000}"
            }

        playedAt?.let {
            tags["UTCDate"] = format(it, "yyyy.MM.dd")
            tags["UTCTime"] = format(it, "HH:mm:ss")
        }

        tags["PlyCount"] = round.halfMoves.toString()

        // Written only when the round actually recorded where it began.
        // Chess960 rounds from before `start_fen` existed carry the Variant tag
        // and no FEN: a reader gets the moves and a clear marker, and cannot
        // replay them. That is a known and documented limitation, not a bug —
        // the position was never stored and is not recoverable from the moves.
        round.startFen?.let {
            tags["SetUp"] = "1"
            tags["FEN"] = it
        }

        termination(round)?.let { tags["Termination"] = it }

        // WhiteElo and BlackElo are deliberately absent. The only rating on a
        // users row is today's, and a PGN Elo means the rating at the time the
        // game was played — writing one would be a lie in the exact place a
        // chess database believes you. It is reconstructible from
        // `rating_history.rating - {white,black}RatingDelta` for the matching
        // row, which is two joins and exists only for rated games: a separate
        // change, not a guess here.

        return buildString {
            for ((key, value) in tags) {
                append("[")
                    .append(key)
                    .append(" \"")
                    .append(escape(value))
                    .append("\"]\n")
            }

            append("\n")
            append(moves)
            append(" ")
            append(tags["Result"])
            append("\n")
        }
    }

    /** Every round given, in order, with a blank line between blocks. */
    fun writeAll(rounds: List<Pair<Game, GameRound>>): String =
        rounds
            .mapNotNull { (game, round) -> write(game, round) }
            .joinToString("\n")

    private fun result(round: GameRound): String =
        when {
            round.status == GameStatus.DRAW -> "1/2-1/2"

            round.winnerSide == GameSide.WHITE -> "1-0"

            round.winnerSide == GameSide.BLACK -> "0-1"

            // Still being played, or ended without a side. `*` is what PGN has
            // for "no result", and every reader understands it.
            else -> "*"
        }

    private fun termination(round: GameRound): String? =
        when {
            // Drawn, as the side whose flag stood could not mate (EG-533), but
            // ended by the flag: lichess writes it so.
            round.conclusionReason == GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL -> "Time forfeit"
            round.status in listOf(GameStatus.FINISH, GameStatus.DRAW, GameStatus.RESIGN) -> "Normal"
            round.status == GameStatus.TIMEOUT -> "Time forfeit"
            round.status in listOf(GameStatus.FORFEIT, GameStatus.CANCEL) -> "Abandoned"
            else -> null
        }

    private fun variantTag(variant: GameVariant): String? =
        when (variant) {
            GameVariant.CLASSIC -> null
            GameVariant.CRAZY_HOUSE -> "Crazyhouse"
            GameVariant.CHESS_960 -> "Chess960"
            GameVariant.KING_OF_HILL -> "King of the Hill"
            GameVariant.THREE_CHECK -> "Three-check"
            GameVariant.ANTICHESS -> "Antichess"
            GameVariant.ATOMIC -> "Atomic"
            GameVariant.HORDE -> "Horde"
            GameVariant.RACING_KINGS -> "Racing Kings"
        }

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun format(
        date: Date,
        pattern: String,
    ): String =
        SimpleDateFormat(pattern)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(date)
}
