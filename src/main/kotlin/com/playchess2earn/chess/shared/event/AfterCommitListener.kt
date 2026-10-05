package com.playchess2earn.chess.shared.event

import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import org.slf4j.LoggerFactory
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener


@Component
class AfterCommitListener(
    private val emailService: EmailService,
    private val liveKitService: LiveKitService,
    private val recordingService: RecordingService,
    private val socket: SimpMessagingTemplate
) {
    private val log = LoggerFactory.getLogger(AfterCommitListener::class.java)

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onSendEmail(event: SendEmailEvent) {
        emailService.sendHtml(event.email)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onCreateLiveKitRoom(event: CreateLiveKitRoomEvent) {
        try {
            // The Room is not needed here: tokens find it by name (== game id).
            val _ = liveKitService.createRoomForGame(event.gameId)
        } catch (e: Exception) {
            // Fail-soft: a LiveKit outage must not break the game start path.
            // The room can be lazily (re)created when the first participant requests a token.
            log.warn("Failed to create LiveKit room for game {}: {}", event.gameId, e.message)
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onDeleteLiveKitRoom(event: DeleteLiveKitRoomEvent) {
        liveKitService.deleteGameRoom(event.gameId)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStartRecording(event: StartRecordingEvent) {
        try {
            recordingService.start(event.gameId, event.roundNumber)
        } catch (e: Exception) {
            // Recording is best-effort; a LiveKit/Egress outage must not break the game.
            log.warn("Failed to start recording for game {}: {}", event.gameId, e.message)
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStopRecording(event: StopRecordingEvent) {
        try {
            recordingService.stop(event.gameId, event.roundNumber)
        } catch (e: Exception) {
            // Even if stop fails, deleting the room (separate listener) will cut
            // the egress shortly after via emptyTimeout.
            log.warn("Failed to stop recording for game {}: {}", event.gameId, e.message)
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStompSend(event: StompSendEvent) {
        socket.convertAndSend(event.destination, event.payload)
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    fun onStompSendToUser(event: StompSendToUserEvent) {
        // User-targeted delivery via an explicit, self-owned topic rather than
        // Spring user-destinations. The latter resolve by `Principal.getName()`
        // (an email here) while we address by userId, and they rely on the
        // in-memory user-registry — both break under a multi-node STOMP relay.
        // A plain `/topic/user/{userId}/...` is ordinary pub/sub that the relay
        // fans out across nodes for free. Only the owner may subscribe: the
        // STOMP rule for /topic/user/{userId}/** compares {userId} with the
        // subscriber's principal (see buildMessageAuthorization).
        socket.convertAndSend("/topic/user/${event.user}${event.destination}", event.payload)
    }
}
