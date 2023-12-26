package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.LoginDto;
import com.playchess2earn.chess.dto.TokenDto;
import com.playchess2earn.chess.dto.UserCreateDto;
import com.playchess2earn.chess.security.jwt.JwtProvider;
import com.playchess2earn.chess.service.UserService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
public class AuthController {

    @Autowired
    private AuthenticationManager authenticationManager;

    @Autowired
    private UserService userService;

    @Autowired
    private JwtProvider jwtProvider;

    @PostMapping("/login")
    public TokenDto login(@RequestBody LoginDto login) {
        Authentication authentication = authenticationManager
                .authenticate(new UsernamePasswordAuthenticationToken(login.getUsername(), login.getPassword()));
        String accessToken = jwtProvider.createAccessToken(authentication);
        String refreshToken = jwtProvider.createRefreshToken();
        return new TokenDto(accessToken, refreshToken);
    }

    @PostMapping("/signup")
    public void signup(@Valid @RequestBody UserCreateDto createDto) {
        userService.create(createDto);
    }

    @GetMapping("/token")
    public TokenDto getToken(@RequestParam String accessToken,
                             @RequestParam String refreshToken) {
        return new TokenDto(accessToken, refreshToken);
    }

    @PostMapping(value = "/token")
    public TokenDto refreshToken(@RequestBody TokenDto tokenDto) {
        return userService.updateRefreshToken(tokenDto);
    }

}
