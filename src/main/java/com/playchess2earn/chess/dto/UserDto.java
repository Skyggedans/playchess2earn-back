package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.Role;
import lombok.Data;

import java.util.List;

@Data
public class UserDto {

    private Long id;

    private String email;

    private String username;

    private List<Role> roles;

}
