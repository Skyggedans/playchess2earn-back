package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

@Data
public class LobbyPriorityDto {

    private Long id;

    @NotEmpty
    private String commission;

    private Long priority;

}
