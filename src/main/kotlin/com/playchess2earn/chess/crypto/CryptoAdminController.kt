package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalDto
import com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRejectDto
import com.playchess2earn.chess.user.UserService
import jakarta.validation.Valid
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Admin withdrawal review. Authorised by the ADMIN-authority URL rules in
 * WebSecurityConfig (the same pattern as /admin/games/cleanup), so no method
 * security here — [approve]/[reject] record the acting admin's id.
 */
@RestController
@RequestMapping("/admin/withdrawals")
class CryptoAdminController(
    private val cryptoWithdrawalService: CryptoWithdrawalService,
    private val userService: UserService,
    private val cryptoWithdrawalFunding: CryptoWithdrawalFunding,
) {
    @GetMapping
    fun list(
        @RequestParam(required = false) status: CryptoWithdrawalStatus?,
    ): List<CryptoWithdrawalDto> = cryptoWithdrawalService.views(cryptoWithdrawalService.pending(status ?: CryptoWithdrawalStatus.REQUESTED))

    /**
     * Wallet addresses shared by more than one account, for review (EG-844):
     * what the alert `CryptoSharedWalletAddress` points at. A flag, not a block.
     */
    @GetMapping("/shared-addresses")
    fun sharedAddresses(): List<CryptoSharedAddress> = cryptoWithdrawalService.sharedAddresses()

    /**
     * Where the player's money came from (EG-861): read this before approving.
     * Every deposit with its public explorer link and what the second chain
     * source says about it now; `contradicted` true means do not approve yet.
     */
    @GetMapping("/{id}/funding")
    fun funding(
        @PathVariable id: Long,
    ): CryptoWithdrawalFundingDto = cryptoWithdrawalFunding.of(id)

    @PostMapping("/{id}/approve")
    fun approve(
        authentication: Authentication,
        @PathVariable id: Long,
    ): CryptoWithdrawalDto {
        val adminId = userService.getAuthenticatedUser(authentication).id!!

        return cryptoWithdrawalService.view(cryptoWithdrawalService.approve(id, adminId))
    }

    @PostMapping("/{id}/reject")
    fun reject(
        authentication: Authentication,
        @PathVariable id: Long,
        @Valid @RequestBody dto: CryptoWithdrawalRejectDto,
    ): CryptoWithdrawalDto {
        val adminId = userService.getAuthenticatedUser(authentication).id!!

        return cryptoWithdrawalService.view(cryptoWithdrawalService.reject(id, adminId, dto.reason))
    }
}
