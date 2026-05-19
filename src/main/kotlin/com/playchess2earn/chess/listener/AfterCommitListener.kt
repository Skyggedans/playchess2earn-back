package com.playchess2earn.chess.listener

import com.playchess2earn.chess.event.DeleteLiveKitRoomEvent
import com.playchess2earn.chess.event.SendEmailEvent
import com.playchess2earn.chess.event.StompSendEvent
import com.playchess2earn.chess.event.StompSendToUserEvent
import com.playchess2earn.chess.service.EmailService
import com.playchess2earn.chess.service.LiveKitService
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

@Component
class AfterCommitListener(
    private val emailService: EmailService,
    private val liveKitService: LiveKitService,
    private val socket: SimpMessagingTemplate
) {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onSendEmail(event: SendEmailEvent) {
        emailService.sendHtml(event.email)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onDeleteLiveKitRoom(event: DeleteLiveKitRoomEvent) {
        liveKitService.deleteGameRoom(event.gameId)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStompSend(event: StompSendEvent) {
        socket.convertAndSend(event.destination, event.payload)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStompSendToUser(event: StompSendToUserEvent) {
        socket.convertAndSendToUser(event.user, event.destination, event.payload)
    }
}