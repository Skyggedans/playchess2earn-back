package com.playchess2earn.chess.crypto

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.web3j.protocol.Web3j
import org.web3j.protocol.core.DefaultBlockParameter
import org.web3j.protocol.core.Request
import org.web3j.protocol.core.methods.response.EthGetTransactionCount
import java.math.BigInteger

class CryptoNonceManagerTest {
    private val ethWeb3j = mock(Web3j::class.java)

    private fun <T> nn(value: T?): T = value as T

    @Suppress("UNCHECKED_CAST")
    private fun seed(count: Long) {
        val request = mock(Request::class.java) as Request<*, EthGetTransactionCount>
        val response = mock(EthGetTransactionCount::class.java)
        given(ethWeb3j.ethGetTransactionCount(nn(anyString()), nn(any(DefaultBlockParameter::class.java))))
            .willReturn(request)
        given(request.send()).willReturn(response)
        given(response.transactionCount).willReturn(BigInteger.valueOf(count))
    }

    @Test
    fun `hands out consecutive nonces from the pending count and re-seeds after reset`() {
        seed(5)
        val manager = CryptoNonceManager(ethWeb3j)

        assertThat(manager.nextEthNonce("0xHot")).isEqualTo(BigInteger.valueOf(5))
        assertThat(manager.nextEthNonce("0xHot")).isEqualTo(BigInteger.valueOf(6))
        assertThat(manager.nextEthNonce("0xHot")).isEqualTo(BigInteger.valueOf(7))

        manager.reset("0xHot")

        // Case-insensitive on the address, and re-reads the chain after a reset.
        assertThat(manager.nextEthNonce("0xhot")).isEqualTo(BigInteger.valueOf(5))
    }
}
