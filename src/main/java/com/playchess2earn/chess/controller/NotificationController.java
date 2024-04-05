package com.playchess2earn.chess.controller;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.playchess2earn.chess.dto.stomp.StompNotificationDto;
import com.playchess2earn.chess.service.NotificationService;

@RestController
@RequestMapping("/notification")
public class NotificationController {

    @Autowired
    private NotificationService notificationService;

    @GetMapping("/{notificationId}")
    public StompNotificationDto getById(Authentication authentication, @PathVariable Long notificationId) {
        return notificationService.getById(authentication, notificationId);
    }

    @GetMapping("/")
    public List<StompNotificationDto> getAll(Authentication authentication) {
        return notificationService.getAllUnread(authentication);
    }

    @DeleteMapping("/{notificationId}")
    public void deleteNotification(Authentication authentication,
            @PathVariable Long notificationId) {
        notificationService.delete(authentication, notificationId);
    }

    @DeleteMapping("/")
    public void deleteAllNotifications(Authentication authentication,
            @PathVariable Long notificationId) {
        notificationService.deleteAll(authentication);
    }

    @PutMapping("/{notificationId}/accept")
    public void accept(Authentication authentication, @PathVariable Long notificationId) {
        notificationService.accept(authentication, notificationId);
    }

    @PutMapping("/{notificationId}/decline")
    public void decline(Authentication authentication, @PathVariable Long notificationId) {
        notificationService.decline(authentication, notificationId);
    }

}
