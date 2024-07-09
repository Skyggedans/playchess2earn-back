package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.stomp.StompNotificationDto
import com.playchess2earn.chess.entity.LobbyGame
import com.playchess2earn.chess.entity.User
import org.springframework.security.core.Authentication

interface NotificationService {
    fun getById(authentication: Authentication, id: Long): StompNotificationDto
    fun getAllUnread(authentication: Authentication): List<StompNotificationDto>
    fun getAllUnread(userId: Long): List<StompNotificationDto>
    fun accept(authentication: Authentication, id: Long)
    fun delete(authentication: Authentication, id: Long)
    fun deleteAll(authentication: Authentication)
    fun decline(authentication: Authentication, id: Long)
    fun sendAllUnread(userId: Long)
    fun sendGameAccepted(byUser: User, game: LobbyGame)
    fun sendInviteToGame(toUser: User, game: LobbyGame)
}