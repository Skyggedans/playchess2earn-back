package com.playchess2earn.chess.dto;

import com.github.bhlangonijr.chesslib.Side;
import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.enums.GameStatus;
import com.playchess2earn.chess.enums.LobbyGameTime;
import lombok.Data;

import java.util.List;

@Data
public class GameDto {

    private String id;

    private String whitePlayerNickname;

    private String blackPlayerNickname;

    private List<GameMove> moves;

    private Integer timeWhitePlayer;

    private Integer timeBlackPlayer;

    private Integer time;

    private Integer timeIncrement;

    private LobbyGameTime gameTime;

    private GameStatus status;

    private String offerNickname;

    private Side currentSide;

    private Side winnerSide;

    private LobbyDto lobby;

}
