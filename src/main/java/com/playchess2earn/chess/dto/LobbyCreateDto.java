package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.GameSideSelection;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameType;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LobbyCreateDto {

    @NotNull(message = "required")
    private BigDecimal bet;

    @Min(value = 0, message = "")
    private Integer time;

    @Min(value = 0, message = "")
    private Integer timeIncrement;

    @NotNull(message = "required")
    private GameTimeLimit timeLimit;

    private Integer ratingRangeMin;
    
    private Integer ratingRangeMax;

    @NotNull(message = "required")
    private GameVariant variant;

    @NotNull(message = "required")
    private Boolean recordable;

    @NotNull(message = "required")
    private GameSideSelection side;

    @NotNull(message = "required")
    private GameType type;

    private String nicknameToChallenge;

}
