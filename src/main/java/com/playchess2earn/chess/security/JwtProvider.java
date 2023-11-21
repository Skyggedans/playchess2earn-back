package com.playchess2earn.chess.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.playchess2earn.chess.dto.GoogleTokenDto;
import com.playchess2earn.chess.dto.JwtCreateDto;
import com.playchess2earn.chess.enums.AuthProvider;
import com.playchess2earn.chess.exception.ApiException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import lombok.SneakyThrows;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.Date;

@Component
public class JwtProvider {

    @Value("${jwt.secretKey}")
    private String secretKey;

    @Value("${jwt.expiration}")
    private long validityInMilliseconds;

    @Autowired
    private ObjectMapper objectMapper;

    @PostConstruct
    protected void init() {
        secretKey = Base64.getEncoder().encodeToString(secretKey.getBytes());
    }

    public String createToken(String subject, AuthProvider provider) {
        JwtCreateDto jwtCreateDto = switch (provider) {
            case LOCAL -> generateLocal(subject);
            case GOOGLE -> generateGoogle(subject);
            default -> throw new ApiException(400, "Provider not found");
        };

        return Jwts.builder()
                .setClaims(jwtCreateDto.getClaims())
                .setIssuedAt(jwtCreateDto.getNow())
                .setExpiration(jwtCreateDto.getValidity())
                .signWith(SignatureAlgorithm.HS256, secretKey)
                .compact();
    }

    public boolean validateToken(String token) {
        Jws<Claims> claimsJws = Jwts.parser().setSigningKey(secretKey).build().parseSignedClaims(token);
        return !claimsJws.getBody().getExpiration().before(new Date());
    }

    public String getUsername(String token) {
        return Jwts.parser().setSigningKey(secretKey).build().parseClaimsJws(token).getBody().getSubject();
    }

    public String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }

    private JwtCreateDto generateLocal(String subject) {
        Date now = new Date();
        return JwtCreateDto.builder()
                .claims(Jwts.claims().subject(subject).build())
                .now(now)
                .validity(new Date(now.getTime() + validityInMilliseconds * 1000))
                .build();
    }

    @SneakyThrows
    private JwtCreateDto generateGoogle(String subject) {
        String[] chunks = subject.split("\\.");
        Base64.Decoder decoder = Base64.getUrlDecoder();

        String payload = new String(decoder.decode(chunks[1]));
        GoogleTokenDto googleTokenDto = objectMapper.readValue(payload, GoogleTokenDto.class);

        Date now = new Date();
        return JwtCreateDto.builder()
                .claims(Jwts.claims().subject(googleTokenDto.getEmail()).build())
                .now(now)
                .validity(new Date(googleTokenDto.getExp() * 1000))
                .build();
    }
}
