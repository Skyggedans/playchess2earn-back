package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.TokenDto;
import com.playchess2earn.chess.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
public class AuthController {

    @Autowired
    private UserService userService;

    @GetMapping("/token")
    public TokenDto getToken(@RequestParam String accessToken,
                             @RequestParam String refreshToken) {
        return new TokenDto(accessToken, refreshToken);
    }

    @PostMapping(value = "/token")
    public TokenDto refreshToken(HttpServletRequest request,
                                 HttpServletResponse response) {
        return userService.updateRefreshToken(request, response);
    }

}
