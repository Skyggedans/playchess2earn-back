package com.playchess2earn.chess.listener;

import com.playchess2earn.chess.entity.LobbyGame;
import jakarta.persistence.PrePersist;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

@Component
public class LobbyListener {

    private final SecureRandom secureRandom = new SecureRandom();
    private final String ALLOWED_CHARACTERS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    @PrePersist
    public void preSave(LobbyGame lobby) {
        lobby.setId(generateRandomId(8));
    }

    public String generateRandomId(int length) {
        StringBuilder stringBuilder = new StringBuilder(length);
        for (int i = 0; i < length; ++i) {
            stringBuilder.append(ALLOWED_CHARACTERS.charAt(secureRandom.nextInt(ALLOWED_CHARACTERS.length())));
        }
        return stringBuilder.toString();
    }

}

