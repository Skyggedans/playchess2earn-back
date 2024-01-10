package com.playchess2earn.chess.dto;

import com.playchess2earn.chess.enums.Role;
import lombok.Data;

import java.util.List;

@Data
public class UserDto {

    private Long id;

    private String email;

    private String nickname;

    private List<Role> roles;

    private String country;

    private String bio;

    private String firstName;

    private String lastName;

    private String fide;

    private String uscf;

    private String ecf;

    private boolean enabled;

    private String avatarUrl;

    private String reputation;

}
