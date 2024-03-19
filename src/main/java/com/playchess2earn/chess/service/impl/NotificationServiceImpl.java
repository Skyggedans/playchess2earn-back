package com.playchess2earn.chess.service.impl;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.playchess2earn.chess.dto.NotificationDto;
import com.playchess2earn.chess.entity.LobbyGame;
import com.playchess2earn.chess.entity.Notification;
import com.playchess2earn.chess.entity.User;
import com.playchess2earn.chess.enums.NotificationType;
import com.playchess2earn.chess.exception.ApiException;
import com.playchess2earn.chess.mapper.NotificationMapper;
import com.playchess2earn.chess.repository.NotificationRepository;
import com.playchess2earn.chess.service.GameService;
import com.playchess2earn.chess.service.LobbyService;
import com.playchess2earn.chess.service.NotificationService;
import com.playchess2earn.chess.service.UserService;

@Service
public class NotificationServiceImpl implements NotificationService {

    private static final String TOPIC_NOTIFICATIONS = "/topic/notifications/%s";

    @Autowired
    private GameService gameService;

    @Autowired
    private LobbyService lobbyService;

    @Autowired
    private NotificationMapper notificationMapper;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private SimpMessagingTemplate socket;

    @Autowired
    private UserService userService;

    @Override
    public NotificationDto getById(Authentication authentication, long id) {
        var user = userService.getAuthenticationUser(authentication);
        var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        return notificationMapper.mapToDto(notification);
    }

    @Override
    public List<NotificationDto> getAllUnread(Authentication authentication) {
        var user = userService.getAuthenticationUser(authentication);

        return getAllUnread(user);
    }

    @Override
    public List<NotificationDto> getAllUnread(User user) {
        return notificationRepository.findAllByToUserIdAndRead(user.getId(), false)
                .stream()
                .map(notificationMapper::mapToDto)
                .toList();
    }

    @Override
    public void delete(Authentication authentication, long id) {
        var user = userService.getAuthenticationUser(authentication);
        var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        notificationRepository.delete(notification);
    }

    @Override
    public void deleteAll(Authentication authentication) {
        var user = userService.getAuthenticationUser(authentication);

        notificationRepository.deleteByToUserId(user.getId());
    }

    @Override
    public void accept(Authentication authentication, long id) {
        var user = userService.getAuthenticationUser(authentication);
        var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        switch (notification.getType()) {
            case GAME_ACCEPTED:
            case INVITE_TO_GAME: {
                var game = notification.getLobbyGame();

                // gameService.createGame(game);
                notificationRepository.delete(notification);

                break;
            }
        }
    }

    @Override
    public void decline(Authentication authentication, long id) {
        var user = userService.getAuthenticationUser(authentication);
        Notification notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        switch (notification.getType()) {
            case GAME_ACCEPTED:
            case INVITE_TO_GAME: {
                var game = notification.getLobbyGame();

                lobbyService.cancelGame(user, game.getId());
                notificationRepository.delete(notification);

                break;
            }
        }

    }

    @Override
    public void sendAllUnread(User user) {
        var notifications = getAllUnread(user);

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, user.getId()), notifications);
    }

    @Override
    public void sendGameAccepted(User byUser, LobbyGame game) {
        var notification = notificationRepository.save(Notification.builder()
                .type(NotificationType.GAME_ACCEPTED)
                .fromUser(byUser)
                .toUser(game.getCreator())
                .lobbyGame(game)
                .build());

        var notifications = List.of(notificationMapper.mapToDto(notification));

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, game.getCreator().getId()), notifications);
    }

    @Override
    public void sendInviteToGame(User toUser, LobbyGame game) {
        var notification = notificationRepository.save(Notification.builder()
                .type(NotificationType.INVITE_TO_GAME)
                .fromUser(game.getCreator())
                .toUser(toUser)
                .lobbyGame(game)
                .build());

        var notifications = List.of(notificationMapper.mapToDto(notification));

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, toUser.getId()), notifications);
    }

}
