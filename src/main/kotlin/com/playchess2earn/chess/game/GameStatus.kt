package com.playchess2earn.chess.game

enum class GameStatus(
    val isInProgress: Boolean,
    private val action: GameAction?,
    private val interaction: GameInteraction?,
) {
    WAITING_FOR_OPPONENT(false, null, null),
    START(true, null, null),
    PROGRESS(true, null, null),
    FINISH(false, null, null),
    TIMEOUT(false, null, null),
    OFFER_DRAW(true, GameAction.OFFER, GameInteraction.DRAW),
    DRAW(false, GameAction.CONFIRM, GameInteraction.DRAW),
    RESIGN(false, null, GameInteraction.RESIGN),
    OFFER_REVERT_MOVE(true, GameAction.OFFER, GameInteraction.REVERT_MOVE),
    REVERT_MOVE(true, GameAction.CONFIRM, GameInteraction.REVERT_MOVE),
    OFFER_REMATCH(false, GameAction.OFFER, GameInteraction.REMATCH),
    CANCEL(false, null, null),

    /**
     * The player's realtime session stayed down past the disconnect grace window,
     * so the game was settled against them. A decisive result like any other —
     * winner, rating and money are settled exactly as on a timeout.
     */
    FORFEIT(false, null, null),
    ;

    companion object {
        /** Games that reached a real conclusion — count as "completed" and toward time played. */
        val FINISHED = listOf(FINISH, TIMEOUT, DRAW, RESIGN, FORFEIT)

        /** Terminal games that had an opponent: concluded plus aborted-after-start. */
        val ENDED = FINISHED + CANCEL

        /**
         * Boards a player may resign: every live state but START, which is
         * aborted instead. A draw offer, a takeback request (one its sender
         * cannot withdraw) or a takeback just granted must not hold a player
         * who wants out.
         */
        val RESIGNABLE = listOf(PROGRESS, OFFER_DRAW, OFFER_REVERT_MOVE, REVERT_MOVE)

        fun getStatus(
            action: GameAction,
            interaction: GameInteraction,
        ): GameStatus =
            entries.find { it.action == action && it.interaction == interaction }
                ?: throw IllegalArgumentException("Invalid GameStatus for action: $action and interaction: $interaction")
    }
}
