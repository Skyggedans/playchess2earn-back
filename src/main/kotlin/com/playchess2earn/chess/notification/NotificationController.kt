package com.playchess2earn.chess.notification

import com.playchess2earn.chess.notification.dto.NotificationFeedDto
import com.playchess2earn.chess.notification.dto.StompNotificationDto
import com.playchess2earn.chess.notification.dto.UnreadCountDto
import org.springframework.data.domain.PageRequest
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

    /**
     * The inbox feed: read and unread, newest first.
     *
     * Kept apart from the unread-only [getAll] below rather than replacing it —
     * that one is the STOMP seed's REST twin and several things still read it
     * as "what is outstanding".
     */
    @GetMapping
    fun getFeed(
        authentication: Authentication,
        @RequestParam(defaultValue = "0") page: Int = 0,
        @RequestParam(defaultValue = "30") size: Int = DEFAULT_PAGE_SIZE,
    ): NotificationFeedDto {
        val bounded = size.coerceIn(1, MAX_PAGE_SIZE)

        return NotificationFeedDto(
            notificationService.getRecent(authentication, PageRequest.of(page.coerceAtLeast(0), bounded)),
        )
    }

    @GetMapping("/unread-count")
    fun unreadCount(authentication: Authentication): UnreadCountDto {
        return UnreadCountDto(notificationService.unreadCount(authentication))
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

    @DeleteMapping
    fun deleteAllNotifications(authentication: Authentication) {
        notificationService.deleteAll(authentication)
    }

    @PutMapping("/read-all")
    fun markAllRead(authentication: Authentication) {
        notificationService.markAllRead(authentication)
    }

    @PutMapping("/{notificationId}/read")
    fun markRead(authentication: Authentication, @PathVariable notificationId: Long) {
        notificationService.markRead(authentication, notificationId)
    }

    @PutMapping("/{notificationId}/accept")
    fun accept(authentication: Authentication, @PathVariable notificationId: Long) {
        notificationService.accept(authentication, notificationId)
    }

    @PutMapping("/{notificationId}/decline")
    fun decline(authentication: Authentication, @PathVariable notificationId: Long) {
        notificationService.decline(authentication, notificationId)
    }

    companion object {
        const val DEFAULT_PAGE_SIZE = 30

        /** A bell, not an export: a caller asking for 10 000 rows gets 100. */
        const val MAX_PAGE_SIZE = 100
    }
}
