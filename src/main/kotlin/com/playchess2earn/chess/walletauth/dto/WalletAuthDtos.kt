package com.playchess2earn.chess.walletauth.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import jakarta.validation.constraints.NotEmpty
import jakarta.validation.constraints.Pattern


@JsonInclude(JsonInclude.Include.NON_NULL)
data class WalletNonceRequestDto(
    @param:JsonProperty("address")
    @field:NotEmpty(message = "required")
    @field:Pattern(regexp = "^0x[0-9a-fA-F]{40}$", message = "address")
    val address: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class WalletNonceDto(
    @param:JsonProperty("nonce")
    val nonce: String,
    /**
     * The finished EIP-4361 text. The client passes this to `personal_sign`
     * VERBATIM and never composes its own.
     */
    @param:JsonProperty("message")
    val message: String,
    @param:JsonProperty("expiresAt")
    val expiresAt: Long,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class WalletVerifyRequestDto(
    @param:JsonProperty("nonce")
    @field:NotEmpty(message = "required")
    val nonce: String,
    @param:JsonProperty("signature")
    @field:NotEmpty(message = "required")
    val signature: String,
)
