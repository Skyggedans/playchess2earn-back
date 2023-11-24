package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

@Data
public class UserChangePasswordDto {

    @NotEmpty
    private String password;

}
