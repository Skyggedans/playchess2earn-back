package com.playchess2earn.chess.dto.gaming;

import lombok.Data;

import java.util.List;

@Data
public class GameDto {

    private String id;

    private String whiteUsername;

    private String blackUsername;

    private List<String> connectedUsers;

    private List<String> sessionIds;

}
