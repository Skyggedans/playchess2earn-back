package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.LobbyStatus;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class LobbyUpdateDto {

    private Long id;

    @NotNull
    private LobbyStatus status;

}
