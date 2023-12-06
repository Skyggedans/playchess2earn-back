package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyRecordMode;
import com.playchess2earn.chess.enums.LobbyTimeMode;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class LobbyCreateDto {

    @NotEmpty
    private String bet;

    @NotNull
    private LobbyTimeMode timeMode;

    private Long time;

    @NotEmpty
    private String ratingRangeMin;

    @NotEmpty
    private String ratingRangeMax;

    @NotEmpty
    private String ratingRange;

    @NotNull
    private LobbyGameMode mode;

    @NotNull
    private LobbyRecordMode recordMode;

    @NotNull
    private LobbyColor color;

}
