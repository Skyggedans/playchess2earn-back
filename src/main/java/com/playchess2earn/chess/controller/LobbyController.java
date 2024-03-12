package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyFilterDto;
import com.playchess2earn.chess.dto.LobbyResponseDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.GameVariant;
import com.playchess2earn.chess.enums.GameLobbyStatus;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.UserService;
import jakarta.validation.Valid;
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

import java.math.BigDecimal;

@RestController
@RequestMapping("/lobby")
public class LobbyController {

    @Autowired
    private UserService userService;

    @Autowired
    private LobbyService lobbyService;

    @GetMapping
    public LobbyResponseDto getLobbies(Pageable pageable,
                                       @RequestParam(required = false) GameLobbyStatus status,
                                       @RequestParam(required = false) Integer time,
                                       @RequestParam(required = false) Integer timeIncrement,
                                       @RequestParam(required = false) GameVariant variant,
                                       @RequestParam(required = false) BigDecimal bet,
                                       @RequestParam(required = false) Boolean recordable,
                                       @RequestParam(required = false) String owner) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        User user = userService.getAuthenticationUser(authentication);
        LobbyFilterDto filter = LobbyFilterDto.builder()
                .status(status)
                .time(time)
                .timeIncrement(timeIncrement)
                .variant(variant)
                .bet(bet)
                .recordable(recordable)
                .owner(owner)
                .build();
        return lobbyService.getLobbies(user, pageable, filter);
    }

    @GetMapping("/{id}")
    public LobbyDto getLobby(@PathVariable String id) {
        return lobbyService.getLobby(id);
    }

    @PostMapping()
    public LobbyDto create(Authentication authentication, @Valid @RequestBody LobbyCreateDto createDto) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.create(user, createDto);
    }

    @PutMapping("/accept/{id}")
    public LobbyDto acceptLobby(Authentication authentication, @PathVariable String id) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.acceptLobby(user, id);
    }

    @PutMapping("/commission")
    public LobbyDto setCommission(Authentication authentication, @Valid @RequestBody LobbyCommissionDto priorityDto) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.setCommission(user, priorityDto);
    }

    @DeleteMapping("/{id}")
    public void cancel(Authentication authentication, @PathVariable String id) {
        User user = userService.getAuthenticationUser(authentication);
        lobbyService.cancel(user, id);
    }

    @DeleteMapping("/challenge")
    public void cancelAllChallenge(Authentication authentication) {
        User user = userService.getAuthenticationUser(authentication);
        lobbyService.cancelAllChallenge(user);
    }

}
