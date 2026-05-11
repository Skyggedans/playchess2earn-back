package com.playchess2earn.chess.controller

import com.playchess2earn.chess.service.LiveKitService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
//@RequestMapping("/recording")
class RecordingController(
    private val liveKitService: LiveKitService
) {
    @GetMapping("/game/{gameId}/recording/token")
    fun getToken(authentication: Authentication?, @PathVariable gameId: String): String {
        return liveKitService.createToken(authentication, gameId)
    }
}