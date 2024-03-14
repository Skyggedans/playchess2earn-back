package com.playchess2earn.chess.service;

import com.playchess2earn.chess.dto.Email;
import org.springframework.scheduling.annotation.Async;

public interface EmailService {

    @Async
    void sendHtml(Email email);

}
