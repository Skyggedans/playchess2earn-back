package com.playchess2earn.chess.enums;

import lombok.Getter;

import java.util.Objects;

@Getter
public enum GameStatus {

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

    private final boolean isInProgress;
    private final GameAction action;
    private final GameInteraction interaction;

    GameStatus(boolean isInProgress, GameAction action, GameInteraction interaction) {
        this.isInProgress = isInProgress;
        this.action = action;
        this.interaction = interaction;
    }

    public static GameStatus getStatus(GameAction action, GameInteraction interaction) {
        for (GameStatus status : values()) {
            if (Objects.equals(status.getAction(), action) && Objects.equals(status.getInteraction(), interaction)) {
                return status;
            }
        }
        return null;
    }

}
