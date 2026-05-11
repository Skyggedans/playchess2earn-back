package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.entity.Game
import com.playchess2earn.chess.exception.LiveKitException
import com.playchess2earn.chess.props.LiveKitProperties
import com.playchess2earn.chess.security.UserPrincipal
import com.playchess2earn.chess.service.LiveKitService
import io.livekit.server.*
import livekit.LivekitModels.Room
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.stereotype.Service
import java.security.SecureRandom

@Service
class LiveKitServiceImpl(
    private val liveKitProps: LiveKitProperties,
    private val roomServiceClient: RoomServiceClient
) : LiveKitService {
    private val secureRandom = SecureRandom()

    override fun createToken(authentication: Authentication?, gameId: String): String {
//        if (!game.status.isInProgress) {
//            throw LiveKitException(
//                HttpStatus.BAD_REQUEST,
//                "Recording can only be used for games that are started"
//            )
//        }
//
//        val isSpectator = game.whitePlayerNickname != authentication.name &&
//                game.blackPlayerNickname != authentication.name

        return AccessToken(liveKitProps.key, liveKitProps.secret)
            .apply {
                name = authentication?.name ?: generateRandomSpectatorId()
                identity = name

                (authentication?.principal as? UserPrincipal)?.apply {
                    metadata = attrs.toMap().toString()
                }

//                addGrants(RoomJoin(!isSpectator), RoomName(game.id))
                addGrants(RoomJoin(true), CanPublish(true), RoomName(gameId))
            }
            .toJwt()
    }

    override fun createRoomForGame(game: Game): Room =
        roomServiceClient.createRoom(game.id)
            .let { call ->
                try {
                    call.execute()
                } catch (e: Exception) {
                    throw LiveKitException(HttpStatus.INTERNAL_SERVER_ERROR, e.message)
                }
            }
            .let { response ->
                if (!response.isSuccessful) {
                    throw LiveKitException(HttpStatus.INTERNAL_SERVER_ERROR, response.message())
                }

                response.body() ?: throw LiveKitException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Got empty room response from LiveKit"
                )
            }

    override fun deleteGameRoom(gameId: String) {
        roomServiceClient.deleteRoom(gameId).let { call ->
            try {
                call.execute()
            } catch (e: Exception) {
                throw LiveKitException(HttpStatus.INTERNAL_SERVER_ERROR, e.message)
            }
        }
    }

    private fun generateRandomSpectatorId(): String {
        val stringBuilder = StringBuilder(16).append("spectator-")

        for (i in 0 until 6) {
            stringBuilder.append(ALLOWED_CHARACTERS[secureRandom.nextInt(ALLOWED_CHARACTERS.length)])
        }

        return stringBuilder.toString()
    }

    companion object {
        private const val ALLOWED_CHARACTERS = "0123456789abcdefghijklmnopqrstuvwxyz"
    }
}