package com.playchess2earn.chess.controller;

import com.playchess2earn.chess.dto.LobbyCreateDto;
import com.playchess2earn.chess.dto.LobbyDto;
import com.playchess2earn.chess.dto.LobbyPriorityDto;
import com.playchess2earn.chess.dto.LobbyUpdateDto;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.LobbyStatus;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.UserService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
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

import java.util.List;

@RestController
@RequestMapping("/lobby")
public class LobbyController {

    @Autowired
    private UserService userService;

    @Autowired
    private LobbyService lobbyService;

    @GetMapping
    public List<LobbyDto> getLobbies(@RequestParam LobbyStatus status) {
        return lobbyService.getLobbies(status);
    }

    @GetMapping("/{id}")
    public LobbyDto getLobby(@PathVariable Long id) {
        return lobbyService.getLobby(id);
    }

    @PostMapping()
    public LobbyDto create(Authentication authentication, @Valid @RequestBody LobbyCreateDto createDto) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.create(user, createDto);
    }

    @PutMapping()
    public LobbyDto update(Authentication authentication, @Valid @RequestBody LobbyUpdateDto updateDto) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.update(user, updateDto);
    }

    @PutMapping("/priority")
    public LobbyDto updatePriority(Authentication authentication, @Valid @RequestBody LobbyPriorityDto priorityDto) {
        User user = userService.getAuthenticationUser(authentication);
        return lobbyService.updatePriority(user, priorityDto);
    }

    @DeleteMapping()
    public void cancel(Authentication authentication) {
        User user = userService.getAuthenticationUser(authentication);
        lobbyService.cancel(user);
    }

}
