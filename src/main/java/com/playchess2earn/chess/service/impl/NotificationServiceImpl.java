package com.playchess2earn.chess.service.impl;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import com.playchess2earn.chess.dto.stomp.StompNotificationDto;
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
    public StompNotificationDto getById(Authentication authentication, long id) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        return notificationMapper.mapToStompDto(notification);
    }

    @Override
    public List<StompNotificationDto> getAllUnread(Authentication authentication) {
        final var user = userService.getAuthenticatedUser(authentication);

        return getAllUnread(user.getId());
    }

    @Override
    public List<StompNotificationDto> getAllUnread(long userId) {
        return notificationRepository.findAllByToUserIdAndRead(userId, false)
                .stream()
                .map(notificationMapper::mapToStompDto)
                .collect(Collectors.toList());
    }

    @Override
    public void delete(Authentication authentication, long id) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        notificationRepository.delete(notification);
    }

    @Override
    public void deleteAll(Authentication authentication) {
        final var user = userService.getAuthenticatedUser(authentication);

        notificationRepository.deleteByToUserId(user.getId());
    }

    @Override
    public void accept(Authentication authentication, long id) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        switch (notification.getType()) {
            case INVITE_TO_GAME: {
                final var game = notification.getLobbyGame();

                gameService.createGame(game);
                sendGameAccepted(game.getCreator(), game);
            }
            default:
        }

        notificationRepository.delete(notification);
    }

    @Override
    public void decline(Authentication authentication, long id) {
        final var user = userService.getAuthenticatedUser(authentication);
        final var notification = notificationRepository.findByIdAndToUserId(id, user.getId())
                .orElseThrow(() -> new ApiException(404, "Notification not found"));

        switch (notification.getType()) {
            case GAME_ACCEPTED, INVITE_TO_GAME: {
                final var game = notification.getLobbyGame();

                lobbyService.cancelGame(user, game.getId());
            }
        }
        
        notificationRepository.delete(notification);
    }

    @Override
    public void sendAllUnread(long userId) {
        final var notifications = getAllUnread(userId);

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, userId), notifications);
    }

    @Override
    public void sendGameAccepted(User byUser, LobbyGame game) {
        final var notification = notificationRepository.save(Notification.builder()
                .type(NotificationType.GAME_ACCEPTED)
                .fromUser(byUser)
                .toUser(game.getCreator())
                .lobbyGame(game)
                .build());

        final var notifications = List.of(notificationMapper.mapToStompDto(notification));

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, game.getCreator().getId()), notifications);
    }

    @Override
    public void sendInviteToGame(User toUser, LobbyGame game) {
        final var notification = notificationRepository.save(Notification.builder()
                .type(NotificationType.INVITE_TO_GAME)
                .fromUser(game.getCreator())
                .toUser(toUser)
                .lobbyGame(game)
                .build());

        final var notifications = List.of(notificationMapper.mapToStompDto(notification));

        socket.convertAndSend(String.format(TOPIC_NOTIFICATIONS, toUser.getId()), notifications);
    }

}
