package com.playchess2earn.chess.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class UserUpdateDto {

    @Size(min = 2, max = 16)
    private String nickname;

    private String country;

    @Size(max = 5000)
    private String bio;

    private String firstName;

    private String lastName;

    private String fide;

    private String uscf;

    private String ecf;

}
