package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.GameSideSelection;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.enums.GameType;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class LobbyGameDto {

    private String id;

    private BigDecimal bet;
    
    private Integer time;
    
    private Integer timeIncrement;
    
    private GameTimeLimit timeLimit;
    
    private Integer ratingRangeMin;
    
    private Integer ratingRangeMax;
    
    private GameVariant variant;
    
    private Boolean recordable;
    
    private GameSideSelection side;
    
    private GameLobbyStatus status;
    
    private UserDto whitePlayer;
    
    private UserDto blackPlayer;
    
    private Boolean whitePlayerOnline;
    
    private Boolean blackPlayerOnline;
    
    private String creatorNickname;
    
    private String acceptedNickname;
    
    private BigDecimal commission;
    
    private GameType type;
    
    private String nicknameToChallenge;
    
    private Date createdAt;
    
    private Integer position;

    private UserDto creator;

}
