package com.playchess2earn.chess.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.enums.CryptoToken

/**
 * Ответ на запрос депозитного адреса.
 *
 * Возвращается `CryptoWalletController.getDepositAddress`. Содержит всё, что нужно UI,
 * чтобы показать пользователю QR + текст "переведи N USDT по этому адресу, нужно K подтверждений".
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class CryptoDepositAddressDto(
    @JsonProperty("network")
    val network: CryptoNetwork,

    @JsonProperty("address")
    val address: String,

    /** Какие токены принимаются по этому адресу (USDT и/или USDC). */
    @JsonProperty("supportedTokens")
    val supportedTokens: List<CryptoToken>,

    /** Сколько блочных подтверждений нужно для зачисления на баланс. */
    @JsonProperty("confirmationsRequired")
    val confirmationsRequired: Int,
)
