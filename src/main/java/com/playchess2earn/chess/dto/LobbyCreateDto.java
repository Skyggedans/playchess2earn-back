package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyGameTime;
import com.playchess2earn.chess.enums.LobbyType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LobbyCreateDto {

    @NotNull
    private BigDecimal bet;

    @Min(value = 0)
    private Integer time;

    @Min(value = 0)
    private Integer timeIncrement;

    @NotNull
    private LobbyGameTime gameTime;

    @Min(value = 0)
    private double ratingRangeMin;

    @Min(value = 0)
    private double ratingRangeMax;

    @NotNull
    private LobbyGameMode mode;

    @NotNull
    private boolean recordMode;

    @NotNull
    private LobbyColor color;

    @NotNull
    private LobbyType type;

    private String nicknameToChallenge;

}
