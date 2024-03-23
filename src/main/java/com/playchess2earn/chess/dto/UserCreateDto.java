package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserCreateDto {

    @Email(message = "notEmail")
    @NotEmpty(message = "required")
    private String email;

    @NotEmpty(message = "required")
    @Size(min = 2, max = 16, message = "length")
    private String nickname;

    @NotEmpty(message = "required")
    @Size(min = 5, message = "length")
    private String password;

}
