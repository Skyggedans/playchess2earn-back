package com.playchess2earn.chess.dto.stomp;

import java.math.BigDecimal;
import java.util.Date;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.enums.GameSideSelection;
import com.playchess2earn.chess.enums.GameTimeLimit;
import com.playchess2earn.chess.enums.GameType;
import com.playchess2earn.chess.enums.GameVariant;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompLobbyGameDto {

    private String id;

    @JsonProperty("b")
    private BigDecimal bet;

    @JsonProperty("t")
    private Integer time;

    @JsonProperty("ti")
    private Integer timeIncrement;

    @JsonProperty("tl")
    private GameTimeLimit timeLimit;

    @JsonProperty("mi")
    private Integer ratingRangeMin;

    @JsonProperty("ma")
    private Integer ratingRangeMax;

    @JsonProperty("v")
    private GameVariant variant;

    @JsonProperty("r")
    private Boolean recordable;

    @JsonProperty("s")
    private GameSideSelection side;

    @JsonProperty("st")
    private GameLobbyStatus status;

    @JsonProperty("wp")
    private StompUserDto whitePlayer;

    @JsonProperty("bp")
    private StompUserDto blackPlayer;

    @JsonProperty("wo")
    private Boolean whitePlayerOnline;

    @JsonProperty("bo")
    private Boolean blackPlayerOnline;

    @JsonProperty("cn")
    private String creatorNickname;

    @JsonProperty("an")
    private String acceptedNickname;

    @JsonProperty("c")
    private BigDecimal commission;

    @JsonProperty("ty")
    private GameType type;

    @JsonProperty("nc")
    private String nicknameToChallenge;

    @JsonProperty("ca")
    private Date createdAt;

    @JsonProperty("p")
    private Integer position;

    @JsonProperty("cr")
    private StompUserDto creator;

}