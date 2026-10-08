package com.playchess2earn.chess.game

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/** How the plies a board was kept as disagreed with the saved game's own (EG-542). */
enum class BoardDesync(
    val tag: String,
) {
    /**
     * The cache holds the start of the row's plies: the write after a move's
     * commit failed or was lost, and the cache kept the position before it.
     */
    CACHE_BEHIND("cache_behind"),

    /**
     * The row holds the start of the cache's plies: the write after a
     * takeback's commit failed or was lost, and the cache kept the ply taken
     * back.
     */
    CACHE_AHEAD("cache_ahead"),

    /** Neither is the start of the other: the same ply, another move. */
    CACHE_DIVERGED("cache_diverged"),

    /** The game's SAN record disagrees with its own move rows (EG-541's U54vb7ZK). */
    RECORD_DIVERGED("record_diverged"),
}

/**
 * Counts the boards a move found out of step with the saved game, and the
 * saved games whose plies do not replay at all.
 *
 * `pc2e.game.board.desync{reason}`: the board cache, or the game's SAN record,
 * disagreed with the move rows. The move was judged on the rows all the same,
 * so a count here is a write that failed or got lost after a commit, caught
 * before it decided anything. `pc2e.game.board.unreplayable`: the rows
 * themselves do not replay, and the move was refused rather than played on a
 * guessed position. Every series is registered at zero, as
 * [GameTimeoutMetrics]'s are.
 *
 * Not `pc2e.game.desync`: that one counts a client's report that its board
 * disagreed with a frame, has no tags (Prometheus refuses a second
 * registration under the same name with another tag-key set), and its alert
 * means a player saw the wrong board. Nobody saw these: the server caught them.
 */
@Component
class GameBoardMetrics(
    registry: MeterRegistry,
) {
    private val desyncs: Map<BoardDesync, Counter> =
        BoardDesync.entries.associateWith { reason ->
            Counter
                .builder(DESYNC_METER)
                .description("Boards found out of step with the saved game's moves, by what disagreed")
                .tag("reason", reason.tag)
                .register(registry)
        }

    private val unreplayable: Counter =
        Counter
            .builder(UNREPLAYABLE_METER)
            .description("Saved games whose moves do not replay into a board")
            .register(registry)

    /**
     * [kept] are the plies the cache or the record held, [plies] the row's.
     * The move goes on, judged on the row.
     */
    fun desync(
        gameId: String,
        reason: BoardDesync,
        kept: List<String>,
        plies: List<String?>,
    ) {
        desyncs.getValue(reason).increment()

        log.warn(
            "Game {}: board {} -- {} plies [{}] against the row's {} [{}]; the move is judged on the row",
            gameId,
            reason.tag,
            kept.size,
            kept.joinToString(" "),
            plies.size,
            plies.joinToString(" "),
        )
    }

    /** The move is refused; [cause] says where the replay stopped. */
    fun unreplayable(
        gameId: String,
        plies: Int,
        cause: String?,
    ) {
        unreplayable.increment()

        log.error("Game {}: its {} plies do not replay into a board ({}); the command is refused", gameId, plies, cause)
    }

    companion object {
        const val DESYNC_METER = "pc2e.game.board.desync"
        const val UNREPLAYABLE_METER = "pc2e.game.board.unreplayable"

        private val log = LoggerFactory.getLogger(GameBoardMetrics::class.java)
    }
}
