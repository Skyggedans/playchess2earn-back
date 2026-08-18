package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.web3j.crypto.Hash
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.methods.response.Log
import java.math.BigInteger


class CryptoEthDepositMonitorTest {

    private val monitor = CryptoEthDepositMonitor(
        ethWeb3j = mock(Web3j::class.java),
        cryptoProperties = CryptoProperties(),
        cryptoAddressRepository = mock(CryptoAddressRepository::class.java),
        cryptoDepositRepository = mock(CryptoDepositRepository::class.java),
        cryptoSyncStateRepository = mock(CryptoSyncStateRepository::class.java),
        cryptoPriceService = CryptoPriceService(),
        cryptoBalanceService = mock(CryptoBalanceService::class.java),
        cryptoDepositIntentService = mock(CryptoDepositIntentService::class.java),
    )

    private val user = User(id = 7L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val ours = "0x70997970C51812dc3A010C7d01b50e0d17dc79C8"
    private val address = CryptoAddress(
        user = user,
        network = CryptoNetwork.ETH,
        address = ours,
        derivationIndex = 7L,
        derivationPath = "m/44'/60'/0'/0/7",
    )
    private val addressMap = mapOf(ours.lowercase() to address)

    private fun topic(address40: String) = "0x" + "0".repeat(24) + address40

    private fun transferLog(
        to: String,
        rawValue: String,
        from: String = "0".repeat(40),
        txHash: String = "0xdeadbeef",
        logIndex: String = "0x0",
    ) = Log().apply {
        topics = listOf(
            Hash.sha3String("Transfer(address,address,uint256)"),
            topic(from),
            topic(to.removePrefix("0x")),
        )
        data = "0x" + BigInteger(rawValue).toString(16)
        transactionHash = txHash
        blockHash = "0xblock"
        setLogIndex(logIndex)
        setBlockNumber("0x64")
    }

    @Test
    fun `parses a USDT transfer to one of our addresses with six-decimal scaling`() {
        // 10_123_456 raw units at 6 decimals = 10.123456 USDT.
        val deposit = monitor.toDeposit(
            transferLog(to = ours, rawValue = "10123456", logIndex = "0x3"),
            CryptoToken.USDT,
            decimals = 6,
            addressByLower = addressMap,
        )

        assertThat(deposit).isNotNull
        assertThat(deposit!!.amount).isEqualByComparingTo("10.123456")
        assertThat(deposit.amountUsd).isEqualByComparingTo("10.1234")
        assertThat(deposit.token).isEqualTo(CryptoToken.USDT)
        assertThat(deposit.user.id).isEqualTo(7L)
        assertThat(deposit.txHash).isEqualTo("0xdeadbeef")
        assertThat(deposit.logIndex).isEqualTo(3)
        assertThat(deposit.status).isEqualTo(CryptoDepositStatus.DETECTED)
        assertThat(deposit.blockNumber).isEqualTo(100L)
    }

    @Test
    fun `ignores a transfer to an address that is not ours`() {
        val deposit = monitor.toDeposit(
            transferLog(to = "0x1111111111111111111111111111111111111111", rawValue = "5000000"),
            CryptoToken.USDC,
            decimals = 6,
            addressByLower = addressMap,
        )

        assertThat(deposit).isNull()
    }

    @Test
    fun `ignores a log without the full topic set`() {
        val malformed = Log().apply { topics = listOf(Hash.sha3String("Transfer(address,address,uint256)")) }

        assertThat(monitor.toDeposit(malformed, CryptoToken.USDT, 6, addressMap)).isNull()
    }
}
