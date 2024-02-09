package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyStatus;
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

    private LobbyStatus status;

    private LobbyGameMode mode;

    private Boolean recordMode;

    private String owner;

}
