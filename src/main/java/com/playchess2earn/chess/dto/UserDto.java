package com.playchess2earn.chess.dto;

import lombok.Data;

@Data
public class UserDto {

    private Long id;

    private String email;

    private String username;

    private String token;

}
