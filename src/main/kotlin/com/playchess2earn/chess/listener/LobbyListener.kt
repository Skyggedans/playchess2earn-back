package com.playchess2earn.chess.listener

import com.playchess2earn.chess.entity.LobbyGame
import jakarta.persistence.PrePersist
import org.springframework.stereotype.Component
import java.security.SecureRandom

@Component
class LobbyListener {
    private val secureRandom = SecureRandom()

    @PrePersist
    fun preSave(lobbyGame: LobbyGame) {
        lobbyGame.id = generateRandomId(8)
    }

    fun generateRandomId(length: Int): String {
        val stringBuilder = StringBuilder(length)

        for (i in 0 until length) {
            stringBuilder.append(ALLOWED_CHARACTERS[secureRandom.nextInt(ALLOWED_CHARACTERS.length)])
        }

        return stringBuilder.toString()
    }

    companion object {
        private const val ALLOWED_CHARACTERS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    }
}