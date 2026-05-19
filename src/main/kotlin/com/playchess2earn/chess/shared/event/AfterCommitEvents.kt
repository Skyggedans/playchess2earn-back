package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.email.EmailDto


data class SendEmailEvent(val email: EmailDto)

data class DeleteLiveKitRoomEvent(val gameId: String)

data class StompSendEvent(val destination: String, val payload: Any)

data class StompSendToUserEvent(val user: String, val destination: String, val payload: Any)

data class LobbyGameInvitedEvent(val invitedUserId: Long, val lobbyGameId: String)

data class LobbyGameAcceptedEvent(val acceptedByUserId: Long, val lobbyGameId: String)

data class LobbyGameReadyToStartEvent(val lobbyGameId: String)

data class NotificationInviteAcceptedEvent(val lobbyGameId: String)

data class NotificationInviteDeclinedEvent(val declinedByUserId: Long, val lobbyGameId: String)
