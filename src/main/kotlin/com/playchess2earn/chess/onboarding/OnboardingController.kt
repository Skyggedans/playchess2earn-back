package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.onboarding.dto.ChessComChallengeDto
import com.playchess2earn.chess.onboarding.dto.ChessComStartRequest
import com.playchess2earn.chess.onboarding.dto.ChessComVerifyResponse
import com.playchess2earn.chess.onboarding.dto.LichessCompleteRequest
import com.playchess2earn.chess.onboarding.dto.LichessStartRequest
import com.playchess2earn.chess.onboarding.dto.LichessStartResponse
import com.playchess2earn.chess.onboarding.dto.LinkedAccountDto
import com.playchess2earn.chess.onboarding.dto.OnboardingCompleteRequest
import com.playchess2earn.chess.onboarding.dto.OnboardingStateDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Current-user onboarding endpoints. All live under `/user/@me/onboarding`, which
 * is NOT in the permitAll list (only the exact `/user/@me` is), so every route
 * here requires authentication via the `anyRequest -> authenticated` fallback.
 */
@RestController
@RequestMapping("/user/@me/onboarding")
class OnboardingController(
    private val userService: UserService,
    private val onboardingService: OnboardingService,
    private val lichessLinkService: LichessLinkService,
    private val chessComLinkService: ChessComLinkService,
) {
    @GetMapping
    fun state(authentication: Authentication): OnboardingStateDto =
        onboardingService.getState(userService.getAuthenticatedUser(authentication))

    @PostMapping("/lichess/start")
    fun lichessStart(
        authentication: Authentication,
        @RequestBody request: LichessStartRequest,
    ): LichessStartResponse = lichessLinkService.start(userService.getAuthenticatedUser(authentication), request.redirectUri)

    @PostMapping("/lichess/complete")
    fun lichessComplete(
        authentication: Authentication,
        @RequestBody request: LichessCompleteRequest,
    ): LinkedAccountDto = lichessLinkService.complete(userService.getAuthenticatedUser(authentication), request.code, request.state)

    @PostMapping("/chesscom/start")
    fun chessComStart(
        authentication: Authentication,
        @RequestBody request: ChessComStartRequest,
    ): ChessComChallengeDto = chessComLinkService.start(userService.getAuthenticatedUser(authentication), request.username)

    @PostMapping("/chesscom/verify")
    fun chessComVerify(authentication: Authentication): ChessComVerifyResponse =
        chessComLinkService.verify(userService.getAuthenticatedUser(authentication))

    @PostMapping("/complete")
    fun complete(
        authentication: Authentication,
        @RequestBody request: OnboardingCompleteRequest,
    ): OnboardingStateDto = onboardingService.complete(authentication, request)
}
