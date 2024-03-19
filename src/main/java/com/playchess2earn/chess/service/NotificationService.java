package com.playchess2earn.chess.service;

import java.util.List;

import org.springframework.security.core.Authentication;

import com.playchess2earn.chess.dto.NotificationDto;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;

public interface NotificationService {

    NotificationDto getById(Authentication authentication, long id);

    List<NotificationDto> getAllUnread(Authentication authentication);

    List<NotificationDto> getAllUnread(User user);
    
    void delete(Authentication authentication, long id);
    
    void deleteAll(Authentication authentication);
    
    void accept(Authentication authentication, long id);
    
    void decline(Authentication authentication, long id);
    
    void sendAllUnread(User user);

    void sendGameAccepted(User byUser, LobbyGame game);

    void sendInviteToGame(User toUser, LobbyGame game);

}
