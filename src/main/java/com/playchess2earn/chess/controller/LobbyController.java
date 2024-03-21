package com.playchess2earn.chess.controller;

import java.math.BigDecimal;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyGameDto;
import com.playchess2earn.chess.dto.LobbyResponseDto;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.UserService;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/lobby")
public class LobbyController {

    @Autowired
    private UserService userService;

    @Autowired
    private LobbyService lobbyService;

    @GetMapping
    public LobbyResponseDto getLobbyGames(Pageable pageable,
            @RequestParam(required = false) GameLobbyStatus status,
            @RequestParam(required = false) Integer time,
            @RequestParam(required = false) Integer timeIncrement,
            @RequestParam(required = false) GameVariant variant,
            @RequestParam(required = false) BigDecimal bet,
            @RequestParam(required = false) Boolean recordable,
            @RequestParam(required = false) String owner) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        var user = userService.getAuthenticationUser(authentication);

        var filter = LobbyFilterDto.builder()
                .status(status)
                .time(time)
                .timeIncrement(timeIncrement)
                .variant(variant)
                .bet(bet)
                .recordable(recordable)
                .owner(owner)
                .build();

        return lobbyService.getGames(user, pageable, filter);
    }

    @GetMapping("/{id}")
    public LobbyGameDto getLobbyGame(@PathVariable String id) {
        return lobbyService.getGame(id);
    }

    @PostMapping()
    public LobbyGameDto create(Authentication authentication, @Valid @RequestBody LobbyCreateDto createDto) {
        var user = userService.getAuthenticationUser(authentication);

        return lobbyService.createGame(user, createDto);
    }

    @PutMapping("/{id}/accept")
    public LobbyGameDto acceptLobby(Authentication authentication, @PathVariable String id) {
        var user = userService.getAuthenticationUser(authentication);

        return lobbyService.acceptGame(user, id);
    }

    @PutMapping("/commission")
    public LobbyGameDto setCommission(Authentication authentication,
            @Valid @RequestBody LobbyCommissionDto priorityDto) {
        var user = userService.getAuthenticationUser(authentication);

        return lobbyService.setCommission(user, priorityDto);
    }

    @DeleteMapping("/{id}")
    public void cancel(Authentication authentication, @PathVariable String id) {
        var user = userService.getAuthenticationUser(authentication);

        lobbyService.cancelGame(user, id);
    }

    @DeleteMapping("/challenge")
    public void cancelAllChallenge(Authentication authentication) {
        var user = userService.getAuthenticationUser(authentication);

        lobbyService.cancelAllChallenges(user);
    }

}
