package com.playchess2earn.chess.service

import com.playchess2earn.chess.dto.EmailDto
import org.springframework.scheduling.annotation.Async

interface EmailService {
    @Async
    fun sendHtml(email: EmailDto)
}