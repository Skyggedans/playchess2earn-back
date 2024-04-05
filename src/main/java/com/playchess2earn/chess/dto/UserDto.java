package com.playchess2earn.chess.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.UserRole;
import lombok.Data;

import java.util.List;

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
    
    private String rating;

}
