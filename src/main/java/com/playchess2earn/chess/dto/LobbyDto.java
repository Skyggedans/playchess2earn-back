package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyRecordMode;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyTimeMode;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LobbyDto {

    private Long id;

    private BigDecimal bet;

    private LobbyTimeMode timeMode;

    private Long time;

    private String ratingRangeMin;

    private String ratingRangeMax;

    private String ratingRange;

    private LobbyGameMode mode;

    private LobbyRecordMode recordMode;

    private LobbyColor color;

    private LobbyStatus status;

    private String whitePlayer;

    private String blackPlayer;

    private boolean whitePlayerOnline;

    private boolean blackPlayerOnline;

    private String creator;

    private BigDecimal commission;

}
