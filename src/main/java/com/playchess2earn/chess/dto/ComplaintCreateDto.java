package com.playchess2earn.chess.dto;

import lombok.Data;

@Data
public class ComplaintCreateDto {

    private String gameId;

    private String reason;

}
