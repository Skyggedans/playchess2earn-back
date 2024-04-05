package com.playchess2earn.chess.dto.stomp;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.GameTimeLimit;

import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompGameDto extends StompGameShortDto {

    @JsonProperty("wp")
    private String whitePlayerNickname;

    @JsonProperty("bp")
    private String blackPlayerNickname;

    @JsonProperty("ws")
    private Integer whitePlayerScore;

    @JsonProperty("bs")
    private Integer blackPlayerScore;

    @JsonProperty("m")
    private List<StompGameMoveDto> moves;

    @JsonProperty("tl")
    private GameTimeLimit timeLimit;

    @JsonProperty("l")
    private StompLobbyGameDto lobby;

}
