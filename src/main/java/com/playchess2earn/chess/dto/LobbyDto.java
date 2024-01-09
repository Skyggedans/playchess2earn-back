package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyRecordMode;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LobbyDto {

    private String id;

    private BigDecimal bet;

    private Integer time;

    private Integer timePerMove;

    private double ratingRangeMin;

    private double ratingRangeMax;

    private LobbyGameMode mode;

    private LobbyRecordMode recordMode;

    private LobbyColor color;

    private LobbyStatus status;

    private String whitePlayer;

    private String blackPlayer;

    private boolean whitePlayerOnline;

    private boolean blackPlayerOnline;

    private String creatorNickname;

    private String confirmedNickname;

    private BigDecimal commission;

    private LobbyType type;

    private String nicknameToChallenge;

}
