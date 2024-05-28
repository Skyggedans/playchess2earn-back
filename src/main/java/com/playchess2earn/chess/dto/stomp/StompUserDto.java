package com.playchess2earn.chess.dto.stomp;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.playchess2earn.chess.enums.UserRole;

import lombok.Data;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StompUserDto {

    private Long id;

    @JsonProperty("e")
    private String email;

    @JsonProperty("n")
    private String nickname;

    @JsonProperty("r")
    private List<UserRole> roles;

    @JsonProperty("c")
    private String country;

    @JsonProperty("b")
    private String bio;

    @JsonProperty("f")
    private String firstName;

    @JsonProperty("l")
    private String lastName;

    @JsonProperty("fi")
    private String fide;

    @JsonProperty("us")
    private String uscf;

    @JsonProperty("ec")
    private String ecf;

    @JsonProperty("en")
    private boolean enabled;

    @JsonProperty("a")
    private String avatarUrl;

    @JsonProperty("ra")
    private Integer rating;

}