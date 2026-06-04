package com.playchess2earn.chess.props

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal

/**
 * Типизированная конфигурация крипто-модуля.
 *
 * Биндится к секции `crypto:` в application.yml. Содержит:
 *   - master-mnemonic — BIP39 фраза (24 слова) для HD-кошелька. Из ENV/KMS.
 *   - networks.eth / networks.trx — параметры сетей (RPC, контракты токенов, лимиты).
 *   - withdrawal — глобальные правила вывода (порог авто-одобрения, дневной лимит).
 *
 * Регистрируется в [ChessApplication] через @EnableConfigurationProperties.
 */
@ConfigurationProperties(prefix = "crypto")
data class CryptoProperties(
    val masterMnemonic: String,
    val mnemonicPassphrase: String = "",
    val networks: Networks,
    val withdrawal: Withdrawal,
) {
    data class Networks(
        val eth: EthNetwork,
        val trx: TrxNetwork,
    )

    data class EthNetwork(
        val enabled: Boolean = true,
        val rpcUrl: String,
        val chainId: Long = 1,
        val confirmationsRequired: Int = 12,
        val hotWalletAddress: String,
        val pollIntervalSeconds: Long = 30,
        val sweepThresholdUsd: BigDecimal = BigDecimal("10"),
        val tokens: Map<String, TokenConfig>,
    )

    data class TrxNetwork(
        val enabled: Boolean = true,
        val apiUrl: String = "https://api.trongrid.io",
        val apiKey: String = "",
        val confirmationsRequired: Int = 20,
        val hotWalletAddress: String,
        val pollIntervalSeconds: Long = 15,
        val sweepThresholdUsd: BigDecimal = BigDecimal("10"),
        val tokens: Map<String, TokenConfig>,
    )

    data class TokenConfig(
        val contractAddress: String,
        val decimals: Int,
    )

    data class Withdrawal(
        val autoApproveThresholdUsd: BigDecimal = BigDecimal("100"),
        val dailyLimitUsd: BigDecimal = BigDecimal("10000"),
    )
}
