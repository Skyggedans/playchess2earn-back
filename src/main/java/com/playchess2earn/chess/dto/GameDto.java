package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.entity.GameMove;
import com.playchess2earn.chess.enums.LobbyGameTime;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class GameDto extends GameShortDto {

    private String id;

    private String whitePlayerNickname;

    private String blackPlayerNickname;

    private List<GameMove> moves;

    private Integer time;

    private Integer timeIncrement;

    private LobbyGameTime gameTime;

    private String offerNickname;

    private LobbyDto lobby;

}
