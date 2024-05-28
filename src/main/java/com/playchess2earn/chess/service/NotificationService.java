package com.playchess2earn.chess.service;

import java.util.List;

import org.springframework.security.core.Authentication;

import com.playchess2earn.chess.dto.stomp.StompNotificationDto;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.User;

public interface NotificationService {

    StompNotificationDto getById(Authentication authentication, long id);

    List<StompNotificationDto> getAllUnread(Authentication authentication);

    List<StompNotificationDto> getAllUnread(long userId);

    void accept(Authentication authentication, long id);

    void delete(Authentication authentication, long id);

    void deleteAll(Authentication authentication);

    void decline(Authentication authentication, long id);

    void sendAllUnread(long userId);

    void sendGameAccepted(User byUser, LobbyGame game);

    void sendInviteToGame(User toUser, LobbyGame game);

}
