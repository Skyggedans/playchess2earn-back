package com.playchess2earn.chess.controller

import com.playchess2earn.chess.dto.CryptoDepositAddressDto
import com.playchess2earn.chess.entity.CryptoAddress
import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.enums.CryptoToken
import com.playchess2earn.chess.props.CryptoProperties
import com.playchess2earn.chess.service.CryptoAddressService
import com.playchess2earn.chess.service.UserService
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * REST API кошелька для пользователя.
 *
 * Endpoint-ы доступны только авторизованным (см. `WebSecurityConfig` — anyRequest authenticated).
 *
 * На этом этапе только чтение: получить/посмотреть депозитные адреса.
 * Запросы на вывод появятся в Этапе 4 (`CryptoWithdrawalController`).
 */
@RestController
@RequestMapping("/wallet")
class CryptoWalletController(
    private val cryptoAddressService: CryptoAddressService,
    private val userService: UserService,
    private val cryptoProperties: CryptoProperties,
) {

    /**
     * Получить депозитный адрес пользователя для конкретной сети.
     *
     * При первом вызове адрес деривируется и сохраняется в БД, далее возвращается тот же.
     *
     * GET `/wallet/deposit-address?network=ETH`
     */
    @GetMapping("/deposit-address")
    fun getDepositAddress(
        authentication: Authentication,
        @RequestParam network: CryptoNetwork,
    ): CryptoDepositAddressDto {
        val user = userService.getAuthenticatedUser(authentication)
        val address = cryptoAddressService.getOrCreate(user, network)
        return toDto(address)
    }

    /**
     * Получить все депозитные адреса пользователя (по всем уже использованным сетям).
     *
     * GET `/wallet/deposit-addresses`
     */
    @GetMapping("/deposit-addresses")
    fun listDepositAddresses(authentication: Authentication): List<CryptoDepositAddressDto> {
        val user = userService.getAuthenticatedUser(authentication)
        return cryptoAddressService.getUserAddresses(user).map { toDto(it) }
    }

    /** Мапит сущность БД в DTO и подмешивает метаданные сети (поддерживаемые токены, confirmations). */
    private fun toDto(addr: CryptoAddress): CryptoDepositAddressDto {
        val tokenKeys: Set<String>
        val confirmations: Int
        when (addr.network) {
            CryptoNetwork.ETH -> {
                tokenKeys = cryptoProperties.networks.eth.tokens.keys
                confirmations = cryptoProperties.networks.eth.confirmationsRequired
            }
            CryptoNetwork.TRX -> {
                tokenKeys = cryptoProperties.networks.trx.tokens.keys
                confirmations = cryptoProperties.networks.trx.confirmationsRequired
            }
        }
        return CryptoDepositAddressDto(
            network = addr.network,
            address = addr.address,
            supportedTokens = tokenKeys.mapNotNull { key ->
                runCatching { CryptoToken.valueOf(key.uppercase()) }.getOrNull()
            },
            confirmationsRequired = confirmations,
        )
    }
}
