package com.playchess2earn.chess.security.jwt;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.repository.UserRepository;
import com.playchess2earn.chess.security.UserPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.Date;

@Component
public class JwtProvider {

    @Value("${jwt.secret-key}")
    private String secretKey;

    @Value("${jwt.access-token-expire-in-hours}")
    private Long accessTokenExpire;

    @Value("${jwt.refresh-token-expire-in-hours}")
    private Long refreshTokenExpire;

    @Autowired
    private UserRepository userRepository;

    @PostConstruct
    protected void init() {
        secretKey = Base64.getEncoder().encodeToString(secretKey.getBytes());
    }

    public String createAccessToken(Authentication authentication) {
        Date now = new Date();
        Date validity = new Date(now.getTime() + accessTokenExpire * 60 * 60 * 1000);
        UserPrincipal user = (UserPrincipal) authentication.getPrincipal();

        return Jwts.builder()
                .signWith(SignatureAlgorithm.HS512, secretKey)
                .setSubject(user.getEmail())
                .claim("role", user.getAuthorities())
                .setIssuedAt(now)
                .setExpiration(validity)
                .compact();
    }

    public String createRefreshToken() {
        Date now = new Date();
        Date validity = new Date(now.getTime() + refreshTokenExpire * 60 * 60 * 1000);

        return Jwts.builder()
                .signWith(SignatureAlgorithm.HS512, secretKey)
                .setIssuedAt(now)
                .setExpiration(validity)
                .compact();
    }

    public boolean validateToken(String accessToken) {
        Jws<Claims> claimsJws = Jwts.parser().setSigningKey(secretKey).build().parseSignedClaims(accessToken);
        return !claimsJws.getBody().getExpiration().before(new Date());
    }

    public Authentication getAuthenticationExpiredToken(String accessToken) {
        String email;
        try {
            email = Jwts.parser().setSigningKey(secretKey).build().parseClaimsJws(accessToken).getBody().getSubject();
        } catch (ExpiredJwtException e) {
            email = e.getClaims().getSubject();
        }
        User user = userRepository.findByEmail(email);

        if (user == null) {
            throw new ApiException(404, "User not found");
        }

        UserPrincipal userPrincipal = new UserPrincipal(user);
        return new UsernamePasswordAuthenticationToken(userPrincipal, "", userPrincipal.getAuthorities());
    }

    public Authentication getAuthentication(String accessToken) {
        String email = Jwts.parser().setSigningKey(secretKey).build().parseClaimsJws(accessToken).getBody().getSubject();
        User user = userRepository.findByEmail(email);

        if (user == null) {
            throw new ApiException(404, "User not found");
        }

        UserPrincipal userPrincipal = new UserPrincipal(user);
        return new UsernamePasswordAuthenticationToken(userPrincipal, "", userPrincipal.getAuthorities());
    }

    public String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }

}
