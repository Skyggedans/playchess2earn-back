package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.kyc.dto.KycStandingDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/**
 * Identity verification, as the person being verified sees it.
 *
 * All three endpoints answer the same [KycStandingDto], so a client that has
 * just uploaded, just submitted, or is merely polling reads one shape and needs
 * one renderer. Authentication comes from the catch-all `authenticated` rule in
 * WebSecurityConfig, as with the wallet.
 *
 * Nothing here hands back a link to the caller's own documents: they uploaded
 * them and do not need them returned, and a signed link to a passport
 * photograph outlives the screenshot somebody takes of it.
 */
@RestController
@RequestMapping("/kyc")
class KycController(
    private val kycService: KycService,
    private val userService: UserService,
) {
    @GetMapping
    fun standing(authentication: Authentication): KycStandingDto =
        kycService.standing(userService.getAuthenticatedUser(authentication))

    @PostMapping("/documents")
    fun upload(
        authentication: Authentication,
        @RequestParam kind: KycDocumentKind,
        @RequestPart("file") file: MultipartFile,
    ): KycStandingDto = kycService.upload(userService.getAuthenticatedUser(authentication), kind, file)

    @PostMapping("/submit")
    fun submit(authentication: Authentication): KycStandingDto =
        kycService.submit(userService.getAuthenticatedUser(authentication))
}
