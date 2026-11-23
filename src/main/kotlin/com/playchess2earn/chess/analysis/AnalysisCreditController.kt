package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.AnalysisCreditPurchaseDto
import com.playchess2earn.chess.analysis.dto.AnalysisCreditPurchaseResultDto
import com.playchess2earn.chess.analysis.dto.AnalysisCreditsDto
import com.playchess2earn.chess.analysis.dto.AnalysisUnlockDto
import com.playchess2earn.chess.analysis.dto.AnalysisUnlockRequestDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.security.UserPrincipal
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The paid AI game analysis (EG-807), signed-in only: the credits, buying a
 * pack from the wallet, and spending a credit on a round. Every refusal is
 * listed on the [AnalysisCreditService] method it comes from.
 */
@RestController
class AnalysisCreditController(
    private val service: AnalysisCreditService,
) {
    /** The caller's credits and the packs on sale, prices included. */
    @GetMapping("/analysis/credits")
    fun credits(authentication: Authentication): AnalysisCreditsDto = service.credits(authentication.userId())

    /** Buys a pack from the wallet balance, once per idempotency key. */
    @PostMapping("/analysis/credits/purchase")
    fun purchase(
        @Valid @RequestBody body: AnalysisCreditPurchaseDto,
        authentication: Authentication,
    ): AnalysisCreditPurchaseResultDto = service.purchase(authentication.userId(), body.packId!!, body.idempotencyKey!!)

    /** Whether the caller has unlocked the round (the current one when `round` is absent), and the questions left. */
    @GetMapping("/game/{gameId}/analysis/unlock")
    fun unlockState(
        @PathVariable gameId: String,
        @RequestParam(required = false) round: Int?,
        authentication: Authentication,
    ): AnalysisUnlockDto = service.unlockState(authentication.userId(), gameId, round)

    /**
     * Spends a credit on the round when it needs one: to unlock it, or for
     * ten more questions once its own are used. Otherwise free, and answered
     * as it stands.
     */
    @PostMapping("/game/{gameId}/analysis/unlock")
    fun unlock(
        @PathVariable gameId: String,
        @RequestBody(required = false) body: AnalysisUnlockRequestDto?,
        authentication: Authentication,
    ): AnalysisUnlockDto = service.unlock(authentication.userId(), gameId, body?.round)

    private fun Authentication.userId(): Long =
        (principal as? UserPrincipal)?.id
            ?: throw ApiException(HttpStatus.UNAUTHORIZED, "Sign in to use the AI analysis")
}
