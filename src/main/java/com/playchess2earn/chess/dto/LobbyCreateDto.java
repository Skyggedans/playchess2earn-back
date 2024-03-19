package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.GameSide;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameType;

import jakarta.validation.constraints.Max;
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
    private GameTimeLimit timeLimit;

    @Min(value = -750)
    @Max(value = 0)
    private Integer ratingRangeMin;
    
    @Min(value = 0)
    @Max(value = 750)
    private Integer ratingRangeMax;

    @NotNull
    private GameVariant variant;

    @NotNull
    private Boolean recordable;

    @NotNull
    private GameSide side;

    @NotNull
    private GameType type;

    private String nicknameToChallenge;

}
