package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserUpdateDto {

    @Size(min = 2, max = 16, message = "length")
    private String nickname;

    private String country;

    @Size(max = 5000, message = "length")
    private String bio;

    private String firstName;

    private String lastName;

}
