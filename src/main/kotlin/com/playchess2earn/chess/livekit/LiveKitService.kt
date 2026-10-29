package com.playchess2earn.chess.livekit

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.storage.S3Properties
import io.livekit.server.*
import livekit.LivekitEgress
import livekit.LivekitModels.ParticipantInfo
import livekit.LivekitModels.Room
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.security.SecureRandom


@Service
class LiveKitService(
    private val liveKitProps: LiveKitProperties,
    private val s3Props: S3Properties,
    private val roomServiceClient: RoomServiceClient,
    private val egressServiceClient: EgressServiceClient,
    private val gameRepository: GameRepository,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(LiveKitService::class.java)
    private val secureRandom = SecureRandom()

    /**
     * Mint a LiveKit access token for the given game.
     *
     *   - players (auth nickname matches white/black) get **publish + subscribe**;
     *   - everyone else (authenticated viewers + anonymous spectators) get
     *     **subscribe only**, with `hidden=true` so they don't appear in
     *     participant lists and `canPublish=false` so they cannot inject
     *     their own video into the recording.
     *
     * Rejects with 404 / 403 / 400 if the game doesn't exist, isn't
     * recordable, or isn't in progress.
     */
    fun createToken(authentication: Authentication?, gameId: String): String {
        val game = gameRepository.findById(gameId).orElseThrow {
            LiveKitException(HttpStatus.NOT_FOUND, "Game $gameId not found")
        }

        if (!game.lobby.recordable) {
            throw LiveKitException(HttpStatus.FORBIDDEN, "Game $gameId is not recordable")
        }

        if (!game.status.isInProgress) {
            throw LiveKitException(
                HttpStatus.BAD_REQUEST,
                "Game $gameId is not in progress (status=${game.status})"
            )
        }

        val userPrincipal = authentication?.principal as? UserPrincipal
        val nickname = userPrincipal?.user?.nickname
        val isPlayer = nickname != null &&
            (nickname == game.whitePlayerNickname || nickname == game.blackPlayerNickname)

        // Stable identity per user so LiveKit cleanly replaces a stale session on
        // reconnect/reload instead of leaving a ghost participant behind. userId is
        // already unique across the two players (white != black), so no suffix is
        // needed — a random suffix would defeat LiveKit's duplicate-identity replace.
        // The capture rule reads a seat's tracks by this identity (GR-PRES-17).
        val playerId = userPrincipal?.id
        val identity = if (isPlayer && playerId != null) {
            playerIdentity(playerId)
        } else {
            generateRandomSpectatorId()
        }

        return AccessToken(liveKitProps.key!!, liveKitProps.secret!!)
            .apply {
                name = nickname ?: "Spectator"
                this.identity = identity

                metadata = buildParticipantMetadata(
                    gameId = gameId,
                    userPrincipal = userPrincipal,
                    nickname = nickname,
                    side = when (nickname) {
                        game.whitePlayerNickname -> "white"
                        game.blackPlayerNickname -> "black"
                        else -> null
                    },
                    isPlayer = isPlayer,
                )

                addGrants(
                    RoomJoin(true),
                    RoomName(gameId),
                    CanPublish(isPlayer),
                    CanPublishData(isPlayer),
                    CanSubscribe(true),
                    Hidden(!isPlayer),
                )
            }
            .toJwt()
    }

    /**
     * Create (or fetch — LiveKit's createRoom is idempotent server-side) a room
     * named after the game id. Configurable empty-timeout and max participants
     * come from [LiveKitProperties].
     */
    fun createRoomForGame(gameId: String): Room {
        log.info("Creating LiveKit room for game {}", gameId)

        return executeWithRetry("createRoom($gameId)") {
            roomServiceClient.createRoom(
                gameId,
                liveKitProps.emptyTimeoutSeconds,
                liveKitProps.maxParticipants,
            )
        }
    }

    /** Names (== game ids) of every currently-live LiveKit room. */
    fun listActiveRoomNames(): List<String> =
        executeWithRetry("listRooms") { roomServiceClient.listRooms(emptyList()) }
            .map { it.name }

    /**
     * [gameId]'s room as LiveKit lists it now, in one attempt: a poll that
     * fails is asked again next tick, and the retry loop's backoff would only
     * hold the caller's thread longer. LiveKitException(BAD_GATEWAY) on a
     * non-2xx (a room never created or gone) or an IOException.
     *
     * A 2xx with no body is refused as well: an empty list would read as
     * every seat dark, and a seat is never judged on a room that was not read.
     */
    fun listParticipants(gameId: String): List<ParticipantInfo> {
        val label = "listParticipants($gameId)"
        val response =
            try {
                roomServiceClient.listParticipants(gameId).execute()
            } catch (e: IOException) {
                throw LiveKitException(HttpStatus.BAD_GATEWAY, "LiveKit $label network error: ${e.message}")
            }

        if (!response.isSuccessful) {
            throw LiveKitException(HttpStatus.BAD_GATEWAY, "LiveKit $label returned HTTP ${response.code()}: ${response.message()}")
        }

        return response.body() ?: throw LiveKitException(HttpStatus.BAD_GATEWAY, "LiveKit $label returned an empty body")
    }

    /**
     * Creates the room for round [roundNumber] of [gameId], while that round
     * is the one being played (EG-546, see RoomRounds.kt). The Room itself is
     * not kept: tokens find it by name (== game id).
     *
     * A round the board has left, or one already over, gets no room, with a
     * WARN. A publication stored before the round was carried names none; it
     * is judged by the board alone, with a WARN.
     */
    fun createRoomForRound(
        gameId: String,
        roundNumber: Int?,
    ) {
        val game = gameRepository.findById(gameId).orElse(null)
        val playing = game != null && if (roundNumber != null) game.isPlaying(roundNumber) else game.status.isInProgress

        if (roundNumber == null) {
            log.warn(
                "A room create for game {} names no round (stored before EG-546); the board is {}, so {}",
                gameId,
                game?.status,
                if (playing) "it is created" else "none is",
            )
        } else if (!playing) {
            log.warn(
                "A room create for game {} round {} came when that round is not being played (the board is on round {}, {}); none is created",
                gameId,
                roundNumber,
                game?.currentRoundNumber,
                game?.status,
            )
        }

        if (!playing) return

        val _ = createRoomForGame(gameId)
    }

    /**
     * Deletes [gameId]'s room once round [roundNumber] has ended and no later
     * round has begun in it (EG-546, see RoomRounds.kt). A rematch plays its
     * next round in the same room, so a delete that comes after the rematch
     * began leaves the room alone, with a WARN.
     *
     * A publication stored before the round was carried names none: the room
     * goes only if the board is over, with a WARN. A game that is gone has
     * nothing left to play in its room.
     */
    fun deleteRoomAfterRound(
        gameId: String,
        roundNumber: Int?,
    ) {
        val game = gameRepository.findById(gameId).orElse(null)
        val ended = game == null || if (roundNumber != null) game.hasEnded(roundNumber) else !game.status.isInProgress

        if (roundNumber == null) {
            log.warn(
                "A room delete for game {} names no round (stored before EG-546); the board is {}, so {}",
                gameId,
                game?.status,
                if (ended) "it is deleted" else "it stays",
            )
        } else if (!ended) {
            log.warn(
                "A room delete for game {} round {} came after the board moved on (round {}, {}); the room stays",
                gameId,
                roundNumber,
                game?.currentRoundNumber,
                game?.status,
            )
        }

        if (!ended) return

        deleteGameRoom(gameId)
    }

    fun deleteGameRoom(gameId: String) {
        log.info("Deleting LiveKit room for game {}", gameId)

        try {
            // The (empty) DeleteRoomResponse carries nothing worth keeping.
            val _ = executeWithRetry("deleteRoom($gameId)") { roomServiceClient.deleteRoom(gameId) }
        } catch (e: LiveKitException) {
            // Room cleanup is best-effort — LiveKit will GC empty rooms by emptyTimeout anyway.
            log.warn("Failed to delete LiveKit room for game {}: {}", gameId, e.message)
        }
    }

    /**
     * Start a Room Composite Egress that records the room (audio + video of
     * all publishers) into an mp4 file uploaded to S3. The file path includes
     * `{time}` so each restart of the same game produces a unique key.
     *
     * Returns the egress id; persist it if you need targeted [stopRecording]
     * before the room ends. Otherwise [stopRecordingForGame] will look it up
     * by room name.
     */
    fun startRecording(gameId: String, roundNumber: Int): LivekitEgress.EgressInfo {
        log.info("Starting recording for game {} round {}", gameId, roundNumber)

        val output = LivekitEgress.EncodedFileOutput.newBuilder()
            .setFileType(LivekitEgress.EncodedFileType.MP4)
            .setFilepath("${recordingPrefix(gameId, roundNumber)}{time}.mp4")
            .setS3(buildS3Upload())
            .build()

        val info = executeWithRetry("startRoomCompositeEgress($gameId)") {
            egressServiceClient.startRoomCompositeEgress(
                roomName = gameId,
                output = output,
                layout = "grid",
            )
        }

        log.info("Recording started for game {} round {}: egressId={}", gameId, roundNumber, info.egressId)

        return info
    }

    fun stopRecording(egressId: String) {
        // The returned EgressInfo only echoes the stop; nothing reads it.
        val _ = executeWithRetry("stopEgress($egressId)") {
            egressServiceClient.stopEgress(egressId)
        }
    }

    /**
     * Stop every active Room Composite Egress associated with this game.
     * Idempotent — safe to call on games without recordings.
     */
    fun stopRecordingForGame(gameId: String) {
        log.info("Stopping recording for game {}", gameId)

        val active = try {
            executeWithRetry("listEgress($gameId)") {
                egressServiceClient.listEgress(roomName = gameId, active = true)
            }
        } catch (e: LiveKitException) {
            log.warn("Failed to list egresses for game {}: {}", gameId, e.message)

            return
        }

        if (active.isEmpty()) {
            log.debug("No active egress for game {}", gameId)

            return
        }

        active.forEach { egress ->
            try {
                // The returned EgressInfo only echoes the stop; nothing reads it.
                val _ = executeWithRetry("stopEgress(${egress.egressId})") {
                    egressServiceClient.stopEgress(egress.egressId)
                }

                log.info("Stopped egress {} for game {}", egress.egressId, gameId)
            } catch (e: LiveKitException) {
                log.warn("Failed to stop egress {} for game {}: {}", egress.egressId, gameId, e.message)
            }
        }
    }

    private fun buildS3Upload(): LivekitEgress.S3Upload {
        val builder = LivekitEgress.S3Upload.newBuilder()
            .setBucket(s3Props.bucket)
            .setRegion(s3Props.region)
            .setForcePathStyle(s3Props.pathStyleAccess)

        if (!s3Props.endpoint.isNullOrBlank()) builder.endpoint = s3Props.endpoint
        if (!s3Props.accessKey.isNullOrBlank()) builder.accessKey = s3Props.accessKey
        if (!s3Props.secretKey.isNullOrBlank()) builder.secret = s3Props.secretKey

        return builder.build()
    }

    private fun <T> executeWithRetry(label: String, call: () -> Call<T>): T {
        var attempt = 0
        var lastError: Exception? = null

        while (attempt <= liveKitProps.maxRetries) {
            attempt++

            try {
                val response: Response<T> = call().execute()

                if (response.isSuccessful) {
                    return response.body() ?: throw LiveKitException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "LiveKit $label returned empty body"
                    )
                }

                // Non-2xx: not a retriable condition unless 5xx.
                val code = response.code()
                val msg = "LiveKit $label returned HTTP $code: ${response.message()}"

                if (code < 500 || attempt > liveKitProps.maxRetries) {
                    throw LiveKitException(HttpStatus.BAD_GATEWAY, msg)
                }

                log.warn("{}; retry {}/{}", msg, attempt, liveKitProps.maxRetries)
            } catch (e: IOException) {
                lastError = e
                log.warn("LiveKit $label network error (attempt {}/{}): {}", attempt, liveKitProps.maxRetries + 1, e.message)

                if (attempt > liveKitProps.maxRetries) break
            }

            // Backoff: 200ms, 400ms, 800ms...
            Thread.sleep(200L * (1L shl (attempt - 1)))
        }

        throw LiveKitException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "LiveKit $label unreachable after $attempt attempts: ${lastError?.message}"
        )
    }

    private fun generateRandomSpectatorId(): String {
        return "spectator-${generateRandomIdSuffix()}"
    }

    private fun generateRandomIdSuffix(): String {
        val stringBuilder = StringBuilder(8)

        for (i in 0 until 6) {
            stringBuilder.append(ALLOWED_CHARACTERS[secureRandom.nextInt(ALLOWED_CHARACTERS.length)])
        }

        return stringBuilder.toString()
    }

    private fun buildParticipantMetadata(
        gameId: String,
        userPrincipal: UserPrincipal?,
        nickname: String?,
        side: String?,
        isPlayer: Boolean,
    ): String = objectMapper.writeValueAsString(
        mapOf(
            "gameId" to gameId,
            "role" to if (isPlayer) "player" else "spectator",
            "userId" to userPrincipal?.id,
            "nickname" to nickname,
            "side" to side,
        ).filterValues { it != null }
    )

    companion object {
        private const val ALLOWED_CHARACTERS = "0123456789abcdefghijklmnopqrstuvwxyz"
    }
}
