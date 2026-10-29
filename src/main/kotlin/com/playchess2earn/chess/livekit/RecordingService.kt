package com.playchess2earn.chess.livekit

import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.storage.S3Properties
import livekit.LivekitEgress
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.time.Duration
import java.time.Instant


@Service
class RecordingService(
    private val liveKitService: LiveKitService,
    private val repo: GameRecordingRepository,
    private val gameRepository: GameRepository,
    private val roundRepository: GameRoundRepository,
    private val s3Props: S3Properties,
    private val s3Presigner: S3Presigner,
    private val recordingAccess: RecordingAccess,
    transactionManager: PlatformTransactionManager,
) {
    companion object {
        private val PRESIGN_TTL: Duration = Duration.ofHours(1)
        private val OPEN_STATES = listOf(
            RecordingStatus.REQUESTING,
            RecordingStatus.STARTING,
            RecordingStatus.RECORDING,
            RecordingStatus.FINALIZING,
        )
    }

    private val log = LoggerFactory.getLogger(RecordingService::class.java)
    // Start/stop are invoked from AFTER_COMMIT listeners. Their state changes
    // must not join the already completed game transaction.
    private val transactions = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    /**
     * Commit the correlation row before contacting LiveKit. A webhook arriving
     * while startRoomCompositeEgress is in flight can therefore update it.
     */
    fun start(gameId: String, roundNumber: Int) {
        // A start can run long after it was published (EG-546). A recording
        // of a round the board has left would record the next round, which
        // plays in the same room, under this round's name.
        val game = gameRepository.findById(gameId).orElse(null)

        if (game == null || !game.isPlaying(roundNumber)) {
            log.warn(
                "Recording start for game {} round {} came when that round is not being played (the board is on round {}, {}); nothing started",
                gameId,
                roundNumber,
                game?.currentRoundNumber,
                game?.status,
            )

            return
        }

        val id = recordingId(gameId, roundNumber)
        val created = transactions.execute {
            val existing = repo.findById(id).orElse(null)
            if (existing == null) {
                repo.save(
                    GameRecording(
                        id = id,
                        gameId = gameId,
                        roundNumber = roundNumber,
                        status = RecordingStatus.REQUESTING,
                    )
                )
                true
            } else if (existing.status == RecordingStatus.FAILED && existing.egressId == null) {
                existing.status = RecordingStatus.REQUESTING
                existing.error = null
                repo.save(existing)
                true
            } else {
                false
            }
        } ?: false

        if (!created) {
            log.warn("Recording already exists for game {} round {}; skipping start", gameId, roundNumber)
            return
        }

        try {
            val info = liveKitService.startRecording(gameId, roundNumber)
            transactions.execute {
                val recording = repo.findById(id).orElseThrow()
                recording.egressId = info.egressId
                if (recording.status == RecordingStatus.REQUESTING) {
                    recording.status = RecordingStatus.STARTING
                }
                repo.save(recording)
                if (info.startedAt > 0 && recording.recordingStartedAt == null) {
                    applyStarted(recording, Instant.ofEpochSecond(0, info.startedAt))
                }
            }
        } catch (e: Exception) {
            transactions.execute {
                repo.findById(id).orElse(null)?.let {
                    it.status = RecordingStatus.FAILED
                    it.error = (e.message ?: "Unable to start egress").take(1024)
                    repo.save(it)
                }
            }
            throw e
        }
    }

    fun stop(gameId: String, roundNumber: Int) {
        val recording = repo.findByGameIdAndRoundNumber(gameId, roundNumber) ?: return
        if (recording.status == RecordingStatus.COMPLETED || recording.status == RecordingStatus.FAILED) return

        val egressId = recording.egressId

        if (egressId != null) {
            liveKitService.stopRecording(egressId)
        } else if (gameRepository.findById(gameId).orElse(null)?.currentRoundNumber == roundNumber) {
            // Which egress is this round's is not known: stop the room's,
            // which only this round plays in.
            liveKitService.stopRecordingForGame(gameId)
        } else {
            // A later round plays in the room now (EG-546): stopping the
            // room's egresses would stop its recording.
            log.warn(
                "Recording stop for game {} round {} has no egress of its own, and a later round plays in the room; its egresses are left alone",
                gameId,
                roundNumber,
            )

            return
        }

        transactions.execute {
            repo.findById(recording.id).orElse(null)?.let {
                if (it.status != RecordingStatus.COMPLETED && it.status != RecordingStatus.FAILED) {
                    it.status = RecordingStatus.FINALIZING
                    repo.save(it)
                }
            }
        }
    }

    @Transactional
    fun markStarted(info: LivekitEgress.EgressInfo) {
        val recording = findForWebhook(info) ?: run {
            log.warn("egress_started for unknown egressId {}", info.egressId)
            return
        }

        recording.egressId = info.egressId
        applyStarted(recording, Instant.ofEpochSecond(0, info.startedAt))
    }

    @Transactional
    fun markEnded(info: LivekitEgress.EgressInfo) {
        val recording = findForWebhook(info) ?: run {
            log.warn("egress_ended for unknown egressId {}", info.egressId)
            return
        }

        recording.egressId = info.egressId
        if (recording.recordingStartedAt == null && info.startedAt > 0) {
            applyStarted(recording, Instant.ofEpochSecond(0, info.startedAt))
        }
        recording.recordingEndedAt = Instant.ofEpochSecond(0, info.endedAt)

        val success = info.status == LivekitEgress.EgressStatus.EGRESS_COMPLETE
        if (success && info.fileResultsCount > 0) {
            val file = info.getFileResults(0)
            recording.s3Key = file.filename
            recording.location = file.location
            recording.durationMs = file.duration / 1_000_000
            recording.fileSizeBytes = file.size
        }

        recording.status = if (success) RecordingStatus.COMPLETED else RecordingStatus.FAILED
        if (!success && info.error.isNotBlank()) recording.error = info.error.take(1024)
        repo.save(recording)
    }

    /**
     * The recording of the round the game is on, for an admin or the panel of
     * an open case about that round. The game is read first to learn the
     * round; a missing game is a 404 that tells nothing new, since the game
     * itself is public at `GET /game/{gameId}`.
     */
    @Transactional(readOnly = true)
    fun getRecordingForGame(
        gameId: String,
        viewer: UserPrincipal,
    ): RecordingDto? {
        val game = gameRepository.findById(gameId).orElse(null) ?: return null

        return getRecordingForRound(gameId, game.currentRoundNumber, viewer)
    }

    /**
     * Refused before the row is read (EG-639): a 403 where there is a video
     * and a 404 where there is none would tell a stranger which rounds were
     * recorded.
     */
    @Transactional(readOnly = true)
    fun getRecordingForRound(
        gameId: String,
        roundNumber: Int,
        viewer: UserPrincipal,
    ): RecordingDto? {
        recordingAccess.requireMayView(viewer, gameId, roundNumber)

        return repo.findByGameIdAndRoundNumber(gameId, roundNumber)?.let(::toDto)
    }

    private fun findForWebhook(info: LivekitEgress.EgressInfo): GameRecording? =
        repo.findByEgressId(info.egressId)
            ?: repo.findFirstByGameIdAndStatusInOrderByRoundNumberDesc(info.roomName, OPEN_STATES)

    private fun applyStarted(recording: GameRecording, startedAt: Instant) {
        recording.recordingStartedAt = startedAt
        if (recording.status != RecordingStatus.FINALIZING && recording.status != RecordingStatus.COMPLETED) {
            recording.status = RecordingStatus.RECORDING
            recording.error = null
        }
        repo.save(recording)

        // The round's start and the offsets of the moves played before it, by
        // targeted updates in the caller's transaction. Not through the round
        // or the moves: those columns are not updatable through the entities,
        // so a round or a game snapshot the game's own transactions write back
        // cannot put an older value over them (EG-457), and a round read here
        // and saved whole cannot write its result back as it was when read,
        // over a game that ended since (EG-519). Refused out loud without the
        // caller's transaction, with the recording write above it.
        check(TransactionSynchronizationManager.isActualTransactionActive()) {
            "recording start for ${recording.gameId} needs the caller's transaction: the round and the move offsets are written in it"
        }

        roundRepository.updateRecordingStartedAt(recording.gameId, recording.roundNumber, startedAt)
        gameRepository.backfillVideoOffsets(recording.gameId, recording.roundNumber, startedAt.toEpochMilli())
    }

    private fun toDto(recording: GameRecording): RecordingDto =
        RecordingDto(
            roundNumber = recording.roundNumber,
            status = recording.status,
            mp4Url = if (recording.status == RecordingStatus.COMPLETED) {
                recording.s3Key?.let(::presignGet)
            } else null,
            durationMs = recording.durationMs,
            startedAt = recording.recordingStartedAt?.toEpochMilli(),
            endedAt = recording.recordingEndedAt?.toEpochMilli(),
            error = recording.error,
        )

    private fun presignGet(key: String): String {
        val request = GetObjectRequest.builder().bucket(s3Props.bucket).key(key).build()
        val presign = GetObjectPresignRequest.builder()
            .signatureDuration(PRESIGN_TTL)
            .getObjectRequest(request)
            .build()
        return s3Presigner.presignGetObject(presign).url().toString()
    }

    private fun recordingId(gameId: String, roundNumber: Int): String = "$gameId:$roundNumber"
}
