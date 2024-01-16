package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.GameAction;
import com.playchess2earn.chess.enums.GameInteraction;
import lombok.Data;

@Data
public class GameInteractionDto {

    private GameAction action;

    private GameInteraction interaction;

}
