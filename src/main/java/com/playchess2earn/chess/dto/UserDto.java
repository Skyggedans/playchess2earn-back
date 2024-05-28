package com.playchess2earn.chess.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.playchess2earn.chess.enums.UserRole;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UserDto {

    private Long id;

    private String email;

    private String nickname;

    private List<UserRole> roles;

    private String country;

    private String bio;

    private String firstName;

    private String lastName;

    private String fide;

    private String uscf;

    private String ecf;
    
    private boolean enabled;
    
    private String avatarUrl;
    
    private Integer rating;

}
