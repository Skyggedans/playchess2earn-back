package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.playchess2earn.chess.crypto.util.CryptoBase58
import com.playchess2earn.chess.crypto.util.CryptoTrxSigner
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.web3j.utils.Numeric

/**
 * Tron sweep via TronGrid: `triggersmartcontract` builds the unsigned TRC-20
 * transfer, [CryptoTrxSigner] signs its raw_data (SHA-256, the key trap), then
 * `broadcasttransaction` submits it.
 *
 * ENERGY GAP (testnet/ops TODO): a TRC-20 transfer burns energy/bandwidth paid in
 * TRX from the *deposit* address. Production must first fund that address with TRX
 * (a gas-station transfer) or delegate energy via Stake 2.0 — not implemented
 * here. Until then this path only completes for addresses that already hold TRX,
 * which is exactly what the Nile/Shasta testnet run must exercise.
 */
@Component
class CryptoTrxSweeper(
    private val trxRestClient: RestClient,
    private val cryptoProperties: CryptoProperties,
    private val cryptoMasterSeedService: CryptoMasterSeedService,
    private val cryptoDepositRepository: CryptoDepositRepository,
    private val objectMapper: ObjectMapper,
) : CryptoSweeper {
    private val log = LoggerFactory.getLogger(javaClass)

    override val network = CryptoNetwork.TRX

    override fun sweep(deposit: CryptoDeposit) {
        if (deposit.sweepTxHash != null) return

        val config = cryptoProperties.networks.trx
        val spec = config.tokens.spec(deposit.token)

        if (spec.contractAddress.isBlank()) return

        val amount = deposit.amount.movePointRight(spec.decimals).toBigInteger()
        val parameter = CryptoTrxSigner.encodeTransferParameter(toHex41(config.hotWalletAddress), amount)

        val triggerBody =
            mapOf(
                "owner_address" to toHex41(deposit.address.address),
                "contract_address" to toHex41(spec.contractAddress),
                "function_selector" to "transfer(address,uint256)",
                "parameter" to parameter,
                "fee_limit" to FEE_LIMIT_SUN,
                "call_value" to 0,
                "visible" to false,
            )

        val trigger =
            trxRestClient
                .post()
                .uri("/wallet/triggersmartcontract")
                .body(triggerBody)
                .retrieve()
                .body(JsonNode::class.java)
        val transaction =
            trigger?.get("transaction") as? ObjectNode
                ?: throw IllegalStateException("triggersmartcontract returned no transaction: $trigger")

        val rawDataHex = transaction.get("raw_data_hex").asText()
        val keyPair = cryptoMasterSeedService.deriveKey(network, deposit.address.derivationIndex)
        val signature = CryptoTrxSigner.sign(rawDataHex, keyPair)

        val broadcastBody =
            transaction.deepCopy().apply {
                set<JsonNode>("signature", objectMapper.createArrayNode().add(signature))
                put("visible", false)
            }
        trxRestClient
            .post()
            .uri("/wallet/broadcasttransaction")
            .body(broadcastBody)
            .retrieve()
            .body(JsonNode::class.java)

        val txId = transaction.get("txID").asText()
        cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEEPING, sweepTxHash = txId))
        log.info("Broadcast TRX token sweep of deposit {} tx {}", deposit.id, txId)
    }

    override fun pollSweep(deposit: CryptoDeposit) {
        val txId = deposit.sweepTxHash ?: return

        val info =
            trxRestClient
                .post()
                .uri("/wallet/gettransactioninfobyid")
                .body(mapOf("value" to txId))
                .retrieve()
                .body(JsonNode::class.java)

        val result = info?.get("receipt")?.get("result")?.asText()

        when {
            result == "SUCCESS" -> {
                cryptoDepositRepository.save(deposit.copy(status = CryptoDepositStatus.SWEPT))
            }

            result != null -> {
                cryptoDepositRepository.save(
                    deposit.copy(status = CryptoDepositStatus.FAILED, failureReason = "Tron sweep result: $result"),
                )
            }
            // no receipt yet — keep polling
        }
    }

    private fun toHex41(address: String): String =
        if (address.startsWith("T")) {
            Numeric.toHexStringNoPrefix(CryptoBase58.decodeChecked(address))
        } else {
            address.removePrefix("0x")
        }

    companion object {
        /** Cap the energy burn at 15 TRX (in sun) per sweep. */
        private const val FEE_LIMIT_SUN = 15_000_000L
    }
}
