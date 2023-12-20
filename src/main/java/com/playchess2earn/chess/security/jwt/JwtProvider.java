package com.playchess2earn.chess.security.jwt;

import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.repository.UserRepository;
import com.playchess2earn.chess.security.UserPrincipal;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.Date;

@Component
public class JwtProvider {

    @Value("${jwt.secret-key}")
    private String secretKey;

    @Value("${jwt.access-cookie-key}")
    private String cookieAccessTokenKey;

    @Value("${jwt.refresh-cookie-key}")
    private String cookieRefreshTokenKey;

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

    public String createRefreshToken(Authentication authentication, HttpServletResponse response) {
        Date now = new Date();
        Date validity = new Date(now.getTime() + refreshTokenExpire * 60 * 60 * 1000);

        String refreshToken = Jwts.builder()
                .signWith(SignatureAlgorithm.HS512, secretKey)
                .setIssuedAt(now)
                .setExpiration(validity)
                .compact();

        UserPrincipal userPrincipal = (UserPrincipal) authentication.getPrincipal();
        User user = userRepository.findByEmail(userPrincipal.getEmail());
        userRepository.updateRefreshToken(user.getId(), refreshToken);

        ResponseCookie cookie = ResponseCookie.from(cookieRefreshTokenKey, refreshToken)
                .httpOnly(true)
                .secure(true)
                .maxAge(refreshTokenExpire * 60 * 60 * 1000)
                .path("/")
                .build();

        response.addHeader("Set-Cookie", cookie.toString());
        return refreshToken;
    }

    public boolean validateToken(String accessToken) {
        Jws<Claims> claimsJws = Jwts.parser().setSigningKey(secretKey).build().parseSignedClaims(accessToken);
        return !claimsJws.getBody().getExpiration().before(new Date());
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
