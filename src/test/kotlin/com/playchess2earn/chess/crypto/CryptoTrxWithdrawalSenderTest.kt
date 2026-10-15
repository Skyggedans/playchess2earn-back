package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withServerError
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.math.BigDecimal
import java.util.Date

/**
 * A TRX withdrawal is claimed before it is broadcast (EG-581).
 *
 * The sender broadcast first and then saved PROCESSING from the copy the
 * processor had listed. A reject that committed in between was written over,
 * and the money was handed back and sent. Now the row is claimed by a
 * conditional update once the transaction is signed: no claim, no broadcast;
 * a broadcast that throws puts the claim back for the next tick.
 *
 * TronGrid is a [MockRestServiceServer] behind the client the sender is given.
 */
class CryptoTrxWithdrawalSenderTest {
    private val repository = mock(CryptoWithdrawalRepository::class.java)
    private val builder = RestClient.builder().baseUrl(TRONGRID)
    private val tronGrid = MockRestServiceServer.bindTo(builder).build()

    private val properties =
        CryptoProperties(
            networks =
                CryptoProperties.Networks(
                    trx =
                        CryptoProperties.Network(
                            enabled = true,
                            hotWalletAddress = HOT,
                            hotWalletPrivateKey = EthHotWallet.HOT_KEY,
                            tokens = CryptoProperties.Tokens(usdt = CryptoProperties.TokenSpec(USDT, 6)),
                        ),
                ),
        )

    private val sender =
        CryptoTrxWithdrawalSender(builder.build(), properties, CryptoEnvSecretProvider(properties), ObjectMapper(), repository)

    /** Whether the row had been claimed when the broadcast reached TronGrid. */
    private var claimedWhenBroadcast: Boolean? = null

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun approved() =
        CryptoWithdrawal(
            id = 5L,
            user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER)),
            network = CryptoNetwork.TRX,
            token = CryptoToken.USDT,
            toAddress = RECIPIENT,
            amount = BigDecimal("100"),
            amountUsd = BigDecimal("100"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("100"),
            netAmount = BigDecimal("99"),
            status = CryptoWithdrawalStatus.APPROVED,
        )

    private fun claimAnswers(rows: Int) {
        given(repository.claimForBroadcast(anyLong(), anyString(), any(), any(), nn(any(Date::class.java)), nn(any(Date::class.java))))
            .willReturn(rows)
        given(repository.releaseClaim(anyLong(), anyString(), nn(any(Date::class.java)))).willReturn(1)
    }

    private fun triggerAnswers() {
        tronGrid
            .expect(requestTo("$TRONGRID/wallet/triggersmartcontract"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(
                withSuccess(
                    """{"result":{"result":true},"transaction":{"txID":"$TX_ID","raw_data_hex":"$RAW_DATA_HEX","raw_data":{}}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )
    }

    private fun claimed() = mockingDetails(repository).invocations.any { it.method.name == "claimForBroadcast" }

    @Test
    fun `a withdrawal no longer approved when it is signed is never broadcast`() {
        // Rejected by an admin after the processor listed it APPROVED.
        claimAnswers(rows = 0)
        triggerAnswers()

        assertThatThrownBy { sender.send(approved()) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("Withdrawal 5 is no longer approved; nothing was sent")

        // No further request was made: a broadcast would have failed the
        // server's expectations.
        tronGrid.verify()
        verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        verify(repository, never()).releaseClaim(anyLong(), anyString(), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a broadcast that fails puts the withdrawal back to approved`() {
        claimAnswers(rows = 1)
        triggerAnswers()
        tronGrid
            .expect(requestTo("$TRONGRID/wallet/broadcasttransaction"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withServerError())

        assertThatThrownBy { sender.send(approved()) }.isInstanceOf(RestClientException::class.java)

        tronGrid.verify()
        val writes = inOrder(repository)
        writes.verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        writes.verify(repository).releaseClaim(eq(5L), nn(eq(TX_ID)), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @Test
    fun `a sent withdrawal is recorded with its txID`() {
        claimAnswers(rows = 1)
        triggerAnswers()
        tronGrid
            .expect(requestTo("$TRONGRID/wallet/broadcasttransaction"))
            .andExpect(method(HttpMethod.POST))
            .andRespond { request ->
                claimedWhenBroadcast = claimed()
                withSuccess("""{"result":true,"txid":"$TX_ID"}""", MediaType.APPLICATION_JSON).createResponse(request)
            }

        val sent = sender.send(approved())

        tronGrid.verify()
        assertThat(claimedWhenBroadcast).`as`("claimed before the broadcast").isTrue()
        assertThat(sent.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(sent.txHash).isEqualTo(TX_ID)
        assertThat(sent.submittedAt).isNotNull()
        assertThat(listOf(sent.nonce, sent.rawTx)).containsOnlyNulls()
        verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        verify(repository, never()).releaseClaim(anyLong(), anyString(), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    private companion object {
        const val TRONGRID = "http://trongrid.test"
        const val TX_ID = "7c2d4f0b9e1a3c5d7f9b1d3f5a7c9e1b3d5f7a9c1e3b5d7f9a1c3e5b7d9f1a3c"

        /** Any bytes sign; these are the signer test's. */
        const val RAW_DATA_HEX = "0a02c1f722080102030405060708"

        val HOT = "41" + "a".repeat(40)
        val USDT = "41" + "c".repeat(40)
        val RECIPIENT = "41" + "b".repeat(40)
    }
}
