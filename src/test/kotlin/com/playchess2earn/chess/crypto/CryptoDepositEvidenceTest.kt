package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.web3j.protocol.core.methods.response.Log
import org.web3j.protocol.core.methods.response.TransactionReceipt
import java.math.BigDecimal

/**
 * What a second, independent chain source must say before a deposit is
 * credited (EG-860). The first node's word alone is real money a player can
 * stake against another player, so a transfer the second source cannot find
 * waits, and one it contradicts is never credited.
 *
 * The fixtures are a real USDT transfer's shape on each chain, read on
 * 2026-11-26 from eth.drpc.org and tron-rpc.publicnode.com.
 */
class CryptoDepositEvidenceTest {
    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    // --- Ethereum -------------------------------------------------------------

    private val usdt = "0xdAC17F958D2ee523a2206206994597C13D831ec7"
    private val ours = "0x2a8780ed72c4d0ca6dca85550c6d6166e44ff387"

    private val ethDeposit =
        CryptoDeposit(
            user = user,
            address = CryptoAddress(user = user, network = CryptoNetwork.ETH, address = ours, derivationIndex = 1, derivationPath = "m/44'/60'/0'/0/1"),
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            txHash = "0xabc",
            logIndex = 7,
            amount = BigDecimal("106.6"),
            amountUsd = BigDecimal("106.6"),
            status = CryptoDepositStatus.CONFIRMED,
            blockNumber = 100,
        )

    private fun transfer(
        address: String = usdt,
        to: String = ours,
        rawAmount: Long = 106_600_000,
        logIndex: Long = 7,
        block: Long = 100,
    ) = Log().apply {
        this.address = address.lowercase()
        topics =
            listOf(
                "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef",
                "0x000000000000000000000000e7a66adb38a31c70a16088bd496097d1e3fc77f3",
                "0x000000000000000000000000" + to.removePrefix("0x").lowercase(),
            )
        data = "0x" + rawAmount.toString(16).padStart(64, '0')
        setLogIndex("0x" + logIndex.toString(16))
        setBlockNumber("0x" + block.toString(16))
    }

    private fun receipt(
        status: String = "0x1",
        vararg logs: Log = arrayOf(transfer()),
    ) = TransactionReceipt().apply {
        this.status = status
        this.logs = logs.toList()
        setBlockNumber("0x64")
    }

    private fun judgeEth(
        receipt: TransactionReceipt?,
        head: Long = 111,
    ) = EthDepositEvidence.judge(receipt, head, ethDeposit, usdt, decimals = 6, confirmationsRequired = 12)

    @Test
    fun `ETH - the same transfer, as deep as required, matches`() {
        assertThat(judgeEth(receipt())).isEqualTo(CryptoDepositVerdict.MATCHES)
    }

    @Test
    fun `ETH - a transaction the second node has not seen waits`() {
        assertThat(judgeEth(null)).isEqualTo(CryptoDepositVerdict.UNAVAILABLE)
    }

    @Test
    fun `ETH - one the second node has seen but not yet as deep waits`() {
        assertThat(judgeEth(receipt(), head = 105)).isEqualTo(CryptoDepositVerdict.UNAVAILABLE)
    }

    @Test
    fun `ETH - a reverted transaction contradicts the deposit`() {
        assertThat(judgeEth(receipt(status = "0x0"))).isEqualTo(CryptoDepositVerdict.MISMATCH)
    }

    @Test
    fun `ETH - another amount, recipient, token, log or block contradicts the deposit`() {
        listOf(
            transfer(rawAmount = 1_000_000_000),
            transfer(to = "0x000000000000000000000000000000000000dead"),
            transfer(address = "0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48"),
            transfer(logIndex = 8),
            transfer(block = 99),
        ).forEach { log ->
            assertThat(judgeEth(receipt(logs = arrayOf(log)))).describedAs(log.toString()).isEqualTo(CryptoDepositVerdict.MISMATCH)
        }
    }

    // --- TRON -----------------------------------------------------------------

    private val trc20Usdt = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t"

    private val trxDeposit =
        CryptoDeposit(
            user = user,
            address = CryptoAddress(user = user, network = CryptoNetwork.TRX, address = "412a8780ed72c4d0ca6dca85550c6d6166e44ff387", derivationIndex = 1, derivationPath = "m/44'/195'/0'/0/1"),
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            txHash = "aa1f",
            logIndex = 0,
            amount = BigDecimal("106.6"),
            amountUsd = BigDecimal("106.6"),
            status = CryptoDepositStatus.CONFIRMED,
            blockNumber = 88_336_017,
        )

    private fun info(
        result: String = "SUCCESS",
        address: String = "a614f803b6fd780986a42c78ec9c7f77e6ded13c",
        to: String = "2a8780ed72c4d0ca6dca85550c6d6166e44ff387",
        data: String = "00000000000000000000000000000000000000000000000000000000065a9640",
        block: Long = 88_336_017,
    ) = TrxTransactionInfo(
        id = "aa1f",
        blockNumber = block,
        receipt = TrxReceipt(result = result),
        log =
            listOf(
                TrxLog(
                    address = address,
                    topics =
                        listOf(
                            "ddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef",
                            "000000000000000000000000e7a66adb38a31c70a16088bd496097d1e3fc77f3",
                            "000000000000000000000000$to",
                        ),
                    data = data,
                ),
            ),
    )

    private fun judgeTrx(info: TrxTransactionInfo?) = TrxDepositEvidence.judge(info, trxDeposit, trc20Usdt, decimals = 6)

    @Test
    fun `TRX - the same transfer, solidified, matches`() {
        assertThat(judgeTrx(info())).isEqualTo(CryptoDepositVerdict.MATCHES)
    }

    @Test
    fun `TRX - a transaction the solidity node does not know yet waits`() {
        assertThat(judgeTrx(null)).isEqualTo(CryptoDepositVerdict.UNAVAILABLE)
        assertThat(judgeTrx(TrxTransactionInfo())).isEqualTo(CryptoDepositVerdict.UNAVAILABLE)
    }

    @Test
    fun `TRX - a failed, other-token, other-recipient, other-amount or other-block transfer contradicts the deposit`() {
        listOf(
            info(result = "REVERT"),
            info(address = "3487b63d30b5b2c87fb7ffa8bcfade38eaac1abe"),
            info(to = "000000000000000000000000000000000000dead"),
            info(data = "000000000000000000000000000000000000000000000000000000003b9aca00"),
            info(block = 88_336_016),
        ).forEach { info ->
            assertThat(judgeTrx(info)).describedAs(info.toString()).isEqualTo(CryptoDepositVerdict.MISMATCH)
        }
    }
}
