package com.playchess2earn.chess.dto.gaming;

import lombok.Data;

@Data
public class GameMessageDto {

    private String type;

    private String sendTo;

    private String sendFrom;

}
