package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.util.CryptoBase58
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.web.client.RestClient
import org.web3j.utils.Numeric


class CryptoTrxDepositMonitorTest {

    private val monitor = CryptoTrxDepositMonitor(
        trxRestClient = mock(RestClient::class.java),
        cryptoProperties = CryptoProperties(),
        cryptoAddressRepository = mock(CryptoAddressRepository::class.java),
        cryptoDepositRepository = mock(CryptoDepositRepository::class.java),
        cryptoSyncStateRepository = mock(CryptoSyncStateRepository::class.java),
        cryptoPriceService = CryptoPriceService(),
        cryptoBalanceService = mock(CryptoBalanceService::class.java),
        cryptoDepositIntentService = mock(CryptoDepositIntentService::class.java),
    )

    private val user = User(id = 3L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))
    private val base58 = "TWer2Ygk5TEheHp3TPuYeqxmB6SsGZmaL6"
    private val hex41 = Numeric.toHexStringNoPrefix(CryptoBase58.decodeChecked(base58)).lowercase()
    private val address = CryptoAddress(
        user = user,
        network = CryptoNetwork.TRX,
        address = base58,
        derivationIndex = 3L,
        derivationPath = "m/44'/195'/0'/0/3",
    )
    private val addressMap = mapOf(hex41 to address)

    @Test
    fun `normalises every TronGrid address shape to the same 41-prefixed hex`() {
        val bareHex = hex41.substring(2) // 40-char raw, no 41 prefix

        assertThat(monitor.normalizeTronAddress(base58)).isEqualTo(hex41)
        assertThat(monitor.normalizeTronAddress(hex41)).isEqualTo(hex41)
        assertThat(monitor.normalizeTronAddress(hex41.uppercase())).isEqualTo(hex41)
        assertThat(monitor.normalizeTronAddress("0x$bareHex")).isEqualTo(hex41)
        assertThat(monitor.normalizeTronAddress(bareHex)).isEqualTo(hex41)
    }

    @Test
    fun `parses a TRC-20 transfer to one of our addresses (hex41 form)`() {
        val event = TrxEvent(
            transactionId = "trx-tx-1",
            blockNumber = 500L,
            eventIndex = 2,
            result = mapOf("from" to "41${"0".repeat(40)}".take(42), "to" to hex41, "value" to "10123456"),
        )

        val deposit = monitor.toDeposit(event, CryptoToken.USDT, decimals = 6, addressByHex41 = addressMap)

        assertThat(deposit).isNotNull
        assertThat(deposit!!.amount).isEqualByComparingTo("10.123456")
        assertThat(deposit.txHash).isEqualTo("trx-tx-1")
        assertThat(deposit.logIndex).isEqualTo(2)
        assertThat(deposit.blockNumber).isEqualTo(500L)
        assertThat(deposit.user.id).isEqualTo(3L)
    }

    @Test
    fun `parses a transfer whose to-address is Base58 (visible mode)`() {
        val event = TrxEvent(
            transactionId = "trx-tx-2",
            blockNumber = 501L,
            eventIndex = 0,
            result = mapOf("to" to base58, "value" to "5000000"),
        )

        val deposit = monitor.toDeposit(event, CryptoToken.USDC, decimals = 6, addressByHex41 = addressMap)

        assertThat(deposit).isNotNull
        assertThat(deposit!!.amount).isEqualByComparingTo("5.0")
    }

    @Test
    fun `ignores a transfer to an address that is not ours`() {
        val event = TrxEvent(
            transactionId = "trx-tx-3",
            blockNumber = 502L,
            eventIndex = 0,
            result = mapOf("to" to "41${"1".repeat(40)}".take(42), "value" to "9000000"),
        )

        assertThat(monitor.toDeposit(event, CryptoToken.USDT, 6, addressMap)).isNull()
    }
}
