package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LobbyFilterDto {

    private String id;

    private BigDecimal bet;

    private Integer time;

    private Integer timeIncrement;

    private GameLobbyStatus status;

    private GameVariant variant;

    private Boolean recordable;

    private String owner;

}
