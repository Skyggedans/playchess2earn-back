package com.playchess2earn.chess.dto;

import io.jsonwebtoken.Claims;
import lombok.Builder;
import lombok.Data;

import java.util.Date;

@Data
@Builder
public class JwtCreateDto {

    private Claims claims;

    private Date now;

    private Date validity;

}
