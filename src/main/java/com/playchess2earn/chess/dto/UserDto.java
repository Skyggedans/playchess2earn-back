package com.playchess2earn.chess.dto;

import jakarta.persistence.Column;
import lombok.Data;

@Data
public class UserDto {

    private Long id;

    @Column(unique = true)
    private String email;

    @Column
    private String username;

}
