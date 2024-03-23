package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class LobbyCommissionDto {

    private String id;

    @NotNull(message = "required")
    private BigDecimal commission;

}
