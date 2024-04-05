package com.playchess2earn.chess.dto.stomp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.playchess2earn.chess.enums.GameAction;
import com.playchess2earn.chess.enums.GameInteraction;
import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompGameInteractionDto {

    private GameAction action;

    private GameInteraction interaction;

}
