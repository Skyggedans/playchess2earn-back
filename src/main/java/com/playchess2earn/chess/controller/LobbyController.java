package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.LobbyCommissionDto;
import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.UserService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/lobby")
public class LobbyController {

    @Autowired
    private UserService userService;

    @Autowired
    private LobbyService lobbyService;

    @GetMapping
    public Page<LobbyDto> getLobbies(Authentication authentication,
                                     Pageable pageable,
                                     @RequestParam LobbyStatus status,
                                     @RequestParam(required = false) String owner) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.getLobbies(user, pageable, status, owner);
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
