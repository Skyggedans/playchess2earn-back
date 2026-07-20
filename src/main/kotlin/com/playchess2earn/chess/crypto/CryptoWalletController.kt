package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoDepositAddressDto
import com.playchess2earn.chess.user.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController


/**
 * User-facing wallet endpoints. Both require authentication (covered by the
 * catch-all `authenticated` rule in WebSecurityConfig) and resolve the caller
 * through Spring Security, the same as every other authenticated controller.
 */
@RestController
@RequestMapping("/wallet")
class CryptoWalletController(
    private val cryptoAddressService: CryptoAddressService,
    private val cryptoProperties: CryptoProperties,
    private val userService: UserService,
) {
    /** Returns the caller's address for [network], deriving it on first request. */
    @GetMapping("/deposit-address")
    fun depositAddress(
        authentication: Authentication,
        @RequestParam network: CryptoNetwork,
    ): CryptoDepositAddressDto {
        val user = userService.getAuthenticatedUser(authentication)

        return toDto(cryptoAddressService.getOrCreate(user, network))
    }

    /** Every address already issued to the caller. */
    @GetMapping("/deposit-addresses")
    fun depositAddresses(authentication: Authentication): List<CryptoDepositAddressDto> {
        val user = userService.getAuthenticatedUser(authentication)

        return cryptoAddressService.getUserAddresses(user).map { toDto(it) }
    }

    private fun toDto(address: CryptoAddress) = CryptoDepositAddressDto(
        network = address.network,
        address = address.address,
        supportedTokens = listOf(CryptoToken.USDT, CryptoToken.USDC),
        confirmationsRequired = cryptoProperties.network(address.network).confirmationsRequired,
    )
}
