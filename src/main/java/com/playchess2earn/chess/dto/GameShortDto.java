package com.playchess2earn.chess.dto;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.enums.GameStatus;
import lombok.Data;

@Data
public class GameShortDto {

    private Integer timeWhitePlayer;

    private Integer timeBlackPlayer;

    private String fen;

    private GameStatus status;

    private Side currentSide;

    private Side winnerSide;

}
