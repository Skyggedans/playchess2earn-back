package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.props.CryptoProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.client.RestClient
import org.web3j.protocol.Web3j
import org.web3j.protocol.http.HttpService

/**
 * Бины блокчейн-клиентов.
 *
 * Создаёт два клиента, используемые сервисами крипто-модуля:
 *   - [ethWeb3j] — web3j клиент к Ethereum JSON-RPC ноде (Alchemy/Infura/своя нода).
 *   - [trxRestClient] — HTTP-клиент к TronGrid REST API (для Tron).
 *
 * Эти клиенты — это "глаза в блокчейн" (читают блоки/события) и "руки" (отправляют tx).
 * Приватные ключи через них НЕ передаются — они генерируются и хранятся локально.
 */
@Configuration
class Web3Config(
    private val cryptoProperties: CryptoProperties,
) {

    /** JSON-RPC клиент Ethereum. Используется для чтения блоков/балансов и отправки tx. */
    @Bean
    fun ethWeb3j(): Web3j =
        Web3j.build(HttpService(cryptoProperties.networks.eth.rpcUrl))

    /**
     * HTTP-клиент к TronGrid REST API.
     * Подставляет `TRON-PRO-API-KEY` если задан (повышает rate limit с 15 до 100 req/s).
     */
    @Bean
    fun trxRestClient(): RestClient {
        val builder = RestClient.builder()
            .baseUrl(cryptoProperties.networks.trx.apiUrl)
        val apiKey = cryptoProperties.networks.trx.apiKey
        if (apiKey.isNotBlank()) {
            builder.defaultHeader("TRON-PRO-API-KEY", apiKey)
        }
        return builder.build()
    }
}
