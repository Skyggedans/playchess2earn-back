package com.playchess2earn.chess.game

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.dto.StompGameDto
import com.playchess2earn.chess.lobby.LobbyGame
import com.playchess2earn.chess.lobby.copy
import com.playchess2earn.scalachesswrapper.LichessGame
import org.springframework.stereotype.Component

/**
 * The frames the server would have published to `/topic/game/{id}` for a
 * stored game, rebuilt through the real mappers — see `docs/frames.md`.
 *
 * For a game played before the recorder existed this is the only way to a
 * fixture; for every game in the base it is the coverage multiplier the
 * client's replay tests run over. Per round it reproduces the publishers in
 * `GameService`, `WebSocketEventListener` and `AnalysisService`: the full
 * snapshot a subscriber gets (round 1's creation frame, a later round's rematch
 * CONFIRM), a short frame per move — checkmate, stalemate and the automatic
 * draws *on* that frame — a short evaluation frame repeating the move, a
 * separate terminal frame only for the endings a player or the clock produce,
 * and the rematch OFFER between rounds.
 *
 * What synthesis does not reproduce: the evaluation's real delay, dropped
 * frames, reconnects — the client harness permutes a fixture for those.
 *
 * Boards are replayed by the same scalachess wrapper that wrote the live `f`,
 * from the round's own start position by UCI — a Chess960 round starts from
 * the back rank that was actually played — and a ply that does not replay
 * refuses the whole sequence: a fixture with a wrong board is worse than none.
 * Clocks are the values stored on each move, not the wall-clock-adjusted ones
 * the mapper computes for a live board.
 */
@Component
class FrameSequenceGenerator(
    private val gameMapper: GameMapper,
    private val lichessMapper: LichessMapper,
    private val objectMapper: ObjectMapper,
) {
    fun synthesize(
        game: Game,
        rounds: List<GameRound>,
    ): List<RecordedFrame> {
        val frames = mutableListOf<RecordedFrame>()
        val ordered = rounds.sortedBy { it.number }
        for ((index, round) in ordered.withIndex()) {
            val seats = round.seats
            // The score a round opens and closes with, counted as the live
            // board counts it (EG-445): by player through each round's seats —
            // every rematch swaps the colours (EG-501) — wins only, annulled
            // rounds out.
            val sequence =
                RoundSequence(
                    game = game,
                    round = round,
                    seats = seats,
                    opening = scoreOf(ordered.take(index), seats),
                    closing = scoreOf(ordered.take(index + 1), seats),
                    isLast = index == ordered.lastIndex,
                )

            frames += sequence.frames()

            if (index < ordered.lastIndex) {
                frames += sequence.rematchOffer()
            }
        }

        return frames
    }

    /**
     * One round's worth of frames, replaying its moves on a fresh board, seated
     * as the round was played — [game] is seated as its last round is.
     */
    private inner class RoundSequence(
        private val game: Game,
        private val round: GameRound,
        private val seats: RoundSeats,
        private val opening: Pair<Int, Int>,
        private val closing: Pair<Int, Int>,
        private val isLast: Boolean,
    ) {
        private val topic = String.format(TOPIC_GAME_ID, game.id)
        private val moves = game.allMoves.filter { it.roundNumber == round.number }.sortedBy { it.number }
        private val earlierMoves = game.allMoves.filter { it.roundNumber < round.number }
        private val variant = lichessMapper.mapToLichessVariant(game.lobby.variant)

        /** Where this round's board started — the row's record, else the variant's own start. */
        private val startFen = (round.startFen?.let { LichessGame.create(variant, it) } ?: LichessGame.create(variant)).fen

        /** The state the round ended in, once [frames] has run. */
        private lateinit var ended: Game
        private var endedAt: Long = 0

        fun frames(): List<RecordedFrame> {
            val board = round.startFen?.let { LichessGame.create(variant, it) } ?: LichessGame.create(variant)
            val basePly = board.ply
            val start = startOfRound(board.fen)
            val startedAt = round.recordingStartedAt?.toEpochMilli() ?: moves.firstOrNull()?.let { it.time - 1 } ?: roundEndedAt()
            val out = mutableListOf(full(start, startedAt))
            val sans = mutableListOf<String>()
            var current = start

            for ((k, move) in moves.withIndex()) {
                replay(board, move)
                check(board.ply == basePly + k + 1) {
                    "ply ${move.number} (${move.uci}) of round ${round.number} in game ${game.id} did not advance the board"
                }
                sans += move.san ?: board.lastMoveSan.orElse("")

                val endsHere = k == moves.lastIndex && round.conclusionReason in ON_MOVE_REASONS

                current =
                    current
                        .copy(
                            allMoves = earlierMoves + moves.take(k + 1),
                            fen = board.fen,
                            sans = sans.joinToString(" "),
                            halfMoves = board.ply,
                            fullMoves = board.fullMoveNumber,
                            currentSide = lichessMapper.mapToGameSide(board.currentColor),
                            status = if (k + 1 >= 2) GameStatus.PROGRESS else GameStatus.START,
                            whitePlayerTime = move.whitePlayerTime,
                            blackPlayerTime = move.blackPlayerTime,
                        ).let { if (endsHere) concluded(it) else it }

                out += short(current, move.time)

                if (move.evaluationCp != null || move.evaluationMate != null) {
                    current =
                        current.copy(
                            evaluationCp = move.evaluationCp,
                            evaluationMate = move.evaluationMate,
                            evaluationDepth = move.evaluationDepth,
                            evaluationBestMove = move.evaluationBestMove,
                            evaluationEngine = move.evaluationEngine,
                        )
                    out += short(current, move.time + EVAL_DELAY_MS)
                }
            }

            if (round.conclusionReason in SEPARATE_TERMINAL_REASONS) {
                current =
                    concluded(current).copy(
                        whitePlayerTime = round.whitePlayerTime,
                        blackPlayerTime = round.blackPlayerTime,
                    )
                out += short(current, roundEndedAt())
            }

            ended = current
            endedAt = out.last().t

            return out
        }

        /** The OFFER frame after this round: the finished board with the flag up. */
        fun rematchOffer(): RecordedFrame =
            full(
                // Who offered is not stored; the loser, or black after a draw,
                // is the synthesis assumption — the harness manifest says who "me" is.
                ended.copy(
                    rematchOffered = true,
                    offerNickname =
                        when (round.winnerSide) {
                            GameSide.WHITE -> seats.blackNickname
                            GameSide.BLACK -> seats.whiteNickname
                            null -> seats.blackNickname
                        },
                ),
                endedAt + 1,
            )

        private fun startOfRound(fen: String): Game =
            game.copy(
                lobby = game.lobby.seatedAs(seats),
                whitePlayerNickname = seats.whiteNickname,
                blackPlayerNickname = seats.blackNickname,
                currentRoundNumber = round.number,
                allMoves = earlierMoves,
                fen = fen,
                sans = null,
                halfMoves = 0,
                fullMoves = 1,
                currentSide = GameSide.WHITE,
                status = GameStatus.START,
                winnerSide = null,
                conclusionReason = null,
                concludedBy = null,
                offerNickname = null,
                rematchOffered = null,
                evaluationCp = null,
                evaluationMate = null,
                evaluationDepth = null,
                evaluationBestMove = null,
                evaluationEngine = null,
                whitePlayerTime = game.lobby.time,
                blackPlayerTime = game.lobby.time,
                whitePlayerScore = opening.first,
                blackPlayerScore = opening.second,
                whiteRatingDelta = null,
                blackRatingDelta = null,
                stakeAmount = null,
                rakeAmount = null,
                settled = null,
                settledAt = null,
            )

        /** The round's ending stamped onto a state, with what only the last round settles. */
        private fun concluded(state: Game): Game =
            state.copy(
                status = round.status,
                currentSide = null,
                winnerSide = round.winnerSide,
                conclusionReason = round.conclusionReason,
                concludedBy = round.concludedBy,
                whitePlayerScore = closing.first,
                blackPlayerScore = closing.second,
                whiteRatingDelta = round.whiteRatingDelta ?: game.whiteRatingDelta.takeIf { isLast },
                blackRatingDelta = round.blackRatingDelta ?: game.blackRatingDelta.takeIf { isLast },
                stakeAmount = game.stakeAmount.takeIf { isLast },
                rakeAmount = game.rakeAmount.takeIf { isLast },
                settled = game.settled.takeIf { isLast },
                settledAt = game.settledAt.takeIf { isLast },
            )

        private fun roundEndedAt(): Long = round.endedAt?.toEpochMilli() ?: (moves.lastOrNull()?.time?.plus(1) ?: 0L)

        private fun replay(
            board: LichessGame,
            move: GameMove,
        ) {
            val failure = runCatching { board.play(move) }.exceptionOrNull()

            if (failure != null) {
                throw IllegalStateException(
                    "ply ${move.number} (${move.uci}) of round ${round.number} in game ${game.id} does not replay",
                    failure,
                )
            }
        }

        private fun full(
            state: Game,
            at: Long,
        ): RecordedFrame = frame(fullDto(state), at)

        private fun short(
            state: Game,
            at: Long,
        ): RecordedFrame = frame(gameMapper.mapToStompShortDto(fullDto(state)), at)

        /** The mapper's frame, with the clocks the record holds rather than the ones it would compute now. */
        private fun fullDto(state: Game): StompGameDto =
            gameMapper
                .mapToStompDto(state)
                .copy(whitePlayerTime = state.whitePlayerTime, blackPlayerTime = state.blackPlayerTime, startFen = startFen)

        private fun frame(
            payload: Any,
            at: Long,
        ): RecordedFrame =
            RecordedFrame(
                t = at,
                node = null,
                dest = topic,
                frame = objectMapper.writeValueAsString(payload),
            )
    }

    /** The series score after [rounds], as `ws` to `bs` for a board seated as [seats]. */
    private fun scoreOf(
        rounds: List<GameRound>,
        seats: RoundSeats,
    ): Pair<Int, Int> {
        val wins = SeriesScore.winsByPlayer(rounds.map { it.outcome })

        return (seats.whitePlayerId?.let { wins[it] } ?: 0) to (seats.blackPlayerId?.let { wins[it] } ?: 0)
    }

    /** The lobby with its two players in [seats]' order: the round may have had them the other way round. */
    private fun LobbyGame.seatedAs(seats: RoundSeats): LobbyGame =
        if (seats.whitePlayerId != null && seats.whitePlayerId == blackPlayer?.id) {
            copy(whitePlayer = blackPlayer, blackPlayer = whitePlayer)
        } else {
            this
        }

    private companion object {
        const val TOPIC_GAME_ID = "/topic/game/%s"

        /** `analysis.move-time-ms`'s default: how long after a move its evaluation lands. */
        const val EVAL_DELAY_MS = 150L

        /** Endings `persistMove` declares on the move frame itself. */
        val ON_MOVE_REASONS =
            setOf(
                GameConclusionReason.CHECKMATE,
                GameConclusionReason.STALEMATE,
                GameConclusionReason.FIFTY_MOVE,
                GameConclusionReason.INSUFFICIENT_MATERIAL,
            )

        /** Endings that arrive as a frame of their own — an interaction or the schedule. */
        val SEPARATE_TERMINAL_REASONS =
            setOf(
                GameConclusionReason.RESIGNATION,
                GameConclusionReason.AGREEMENT,
                GameConclusionReason.TIMEOUT,
                GameConclusionReason.DISCONNECT,
                GameConclusionReason.ABORTED,
                GameConclusionReason.TIMEOUT_INSUFFICIENT_MATERIAL,
                GameConclusionReason.CAPTURE_LOST,
            )
    }
}
