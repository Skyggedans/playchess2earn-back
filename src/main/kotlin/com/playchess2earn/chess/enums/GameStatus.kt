package com.playchess2earn.chess.enums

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
    GIVE_UP(false, null, GameInteraction.GIVE_UP),
    OFFER_REVERT_MOVE(true, GameAction.OFFER, GameInteraction.REVERT_MOVE),
    REVERT_MOVE(true, GameAction.CONFIRM, GameInteraction.REVERT_MOVE),
    OFFER_REMATCH(false, GameAction.OFFER, GameInteraction.REMATCH),
    CANCEL(false, null, null);

    companion object {
        fun getStatus(action: GameAction, interaction: GameInteraction): GameStatus =
            entries.find { it.action == action && it.interaction == interaction }
                ?: throw IllegalArgumentException("Invalid GameStatus for action: $action and interaction: $interaction")
    }
}