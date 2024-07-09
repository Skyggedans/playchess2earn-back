package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.stomp.StompNotificationDto
import com.playchess2earn.chess.service.NotificationService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/notification")
class NotificationController(
    private val notificationService: NotificationService
) {
    @GetMapping("/{notificationId}")
    fun getById(authentication: Authentication, @PathVariable notificationId: Long): StompNotificationDto {
        return notificationService.getById(authentication, notificationId)
    }

    @GetMapping("/")
    fun getAll(authentication: Authentication): List<StompNotificationDto> {
        return notificationService.getAllUnread(authentication)
    }

    @DeleteMapping("/{notificationId}")
    fun deleteNotification(
        authentication: Authentication, @PathVariable notificationId: Long
    ) {
        notificationService.delete(authentication, notificationId)
    }

    @DeleteMapping("/")
    fun deleteAllNotifications(
        authentication: Authentication, @PathVariable notificationId: Long
    ) {
        notificationService.deleteAll(authentication)
    }

    @PutMapping("/{notificationId}/accept")
    fun accept(authentication: Authentication, @PathVariable notificationId: Long) {
        notificationService.accept(authentication, notificationId)
    }

    @PutMapping("/{notificationId}/decline")
    fun decline(authentication: Authentication, @PathVariable notificationId: Long) {
        notificationService.decline(authentication, notificationId)
    }
}