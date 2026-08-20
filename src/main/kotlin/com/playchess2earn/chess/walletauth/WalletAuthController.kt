package com.playchess2earn.chess.walletauth

import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.dto.TokenDto
import com.playchess2earn.chess.walletauth.dto.WalletNonceDto
import com.playchess2earn.chess.walletauth.dto.WalletNonceRequestDto
import com.playchess2earn.chess.walletauth.dto.WalletVerifyRequestDto
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Sign in with an Ethereum wallet.
 *
 * Both endpoints are anonymous by definition: the challenge is issued before
 * anyone is authenticated, and redeeming it IS the authentication. Note they are
 * two path segments, so the existing single-segment permit rule for `/auth`
 * does NOT cover them — `PathPattern` wildcards match within one segment only.
 * See `WebSecurityConfig`.
 */
@RestController
@RequestMapping("/auth/wallet")
class WalletAuthController(
    private val walletAuthService: WalletAuthService,
) {
    @PostMapping("/nonce")
    fun nonce(
        @Valid @RequestBody request: WalletNonceRequestDto,
        @RequestHeader(value = "Origin", required = false) origin: String?,
        servletRequest: HttpServletRequest,
    ): WalletNonceDto =
        walletAuthService.challenge(
            address = request.address,
            origin = origin,
            clientKey = ClientIpUtil.resolve(servletRequest) ?: "unknown",
        )

    @PostMapping("/verify")
    fun verify(
        @Valid @RequestBody request: WalletVerifyRequestDto,
        servletRequest: HttpServletRequest,
    ): TokenDto = walletAuthService.verify(request.nonce, request.signature, servletRequest)
}
