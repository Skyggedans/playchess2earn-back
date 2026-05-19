package com.playchess2earn.chess.event

import com.playchess2earn.chess.dto.EmailDto

data class SendEmailEvent(val email: EmailDto)

data class DeleteLiveKitRoomEvent(val gameId: String)

data class StompSendEvent(val destination: String, val payload: Any)

data class StompSendToUserEvent(val user: String, val destination: String, val payload: Any)
