package com.playchess2earn.chess.game


/**
 * How a game reached its end, as a rule rather than as a status.
 *
 * [GameStatus] says what the row became; this says why. The two are not the
 * same question: `DRAW` covers an agreement, a stalemate, the fifty-move rule
 * and a dead position, and `FINISH` covers only checkmate. The result screen
 * has to name the actual cause ("Draw by agreement", "You resigned"), and
 * without this the client was re-deriving it from the FEN and from which side
 * happened to be the winner — a guess that could not tell an agreed draw from a
 * stalemate at all.
 *
 * Pairs with `Game.concludedBy`, which names *who* chose it. The two are
 * orthogonal: `concludedBy` is set for [RESIGNATION] and [AGREEMENT], and null
 * for every reason a rule produced on its own -- except on a voided round
 * ([NO_FIRST_MOVE], or [DISCONNECT] or [CAPTURE_LOST] before the first moves),
 * which has no winner to tell the two players apart: there it names the player
 * whose absence voided it. A [CAPTURE_LOST] round voided because both seats
 * lapsed blames the platform, not a player, and names nobody.
 *
 * There is deliberately no THREEFOLD: scalachess's `autoDraw` does not fire on
 * repetition and the product has no claim mechanism, so a threefold draw is not
 * an ending this server can currently produce. Adding the value before the
 * ending exists would put a reason on screen that nothing can ever write.
 */
enum class GameConclusionReason {
    CHECKMATE,
    RESIGNATION,
    TIMEOUT,

    /** Lost by staying offline past the disconnect grace window. */
    DISCONNECT,

    /** A draw offer that the other player accepted. */
    AGREEMENT,
    STALEMATE,
    FIFTY_MOVE,

    /** Neither side has the material to mate — a dead position. */
    INSUFFICIENT_MATERIAL,

    /** Cancelled before it could finish: by a player, or by the stale sweep. */
    ABORTED,

    /**
     * A side's first move of a timed round not made within the window
     * ([GameFirstMoveProperties]): the round is voided, or lost on an arena
     * board.
     */
    NO_FIRST_MOVE,

    /**
     * The flag fell, against a side that cannot mate by any series of legal
     * moves (EG-533, FIDE 6.9): a draw, under the variant's rule.
     */
    TIMEOUT_INSUFFICIENT_MATERIAL,

    /**
     * A required capture (camera, microphone or screen) stayed down past its
     * lapse in a Full game (GR-PRES-17, EG-639): a forfeit to the opponent, or
     * a void before both sides have moved or with both seats down.
     */
    CAPTURE_LOST,
}
