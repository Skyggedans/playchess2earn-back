package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserCreateDto {

    @Email
    @NotEmpty
    private String email;

    @NotEmpty
    @Size(min = 2, max = 16)
    private String nickname;

    @NotEmpty
    @Size(min = 5)
    private String password;

}
