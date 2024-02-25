package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.playchess2earn.chess.enums.LobbyColor;
import com.playchess2earn.chess.enums.LobbyGameMode;
import com.playchess2earn.chess.enums.LobbyGameTime;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.enums.LobbyType;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LobbyDto {

    private String id;

    private BigDecimal bet;

    private Integer time;

    private Integer timeIncrement;

    private LobbyGameTime gameTime;

    private double ratingRangeMin;

    private double ratingRangeMax;

    private LobbyGameMode mode;

    private boolean recordMode;

    private LobbyColor color;

    private LobbyStatus status;

    private UserDto whitePlayer;

    private UserDto blackPlayer;

    private boolean whitePlayerOnline;

    private boolean blackPlayerOnline;

    private String creatorNickname;

    private String acceptedNickname;

    private BigDecimal commission;

    private LobbyType type;

    private String nicknameToChallenge;

    private Date createdAt;

    private Integer position;

}
