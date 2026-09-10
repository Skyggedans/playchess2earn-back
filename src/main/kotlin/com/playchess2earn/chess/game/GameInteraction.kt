package com.playchess2earn.chess.game


enum class GameInteraction {
    DRAW,
    RESIGN,
    REVERT_MOVE,
    CANCEL_GAME,
    REMATCH,

    /**
     * Hand the opponent extra time on their clock.
     *
     * Unlike the others this pairs with no [GameStatus] — the game stays in
     * PROGRESS — so it must never be routed through the offer machinery, which
     * looks a status up by (action, interaction) and throws when there is none.
     */
    ADD_TIME,
}