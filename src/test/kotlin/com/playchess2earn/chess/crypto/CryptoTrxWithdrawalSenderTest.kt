package com.playchess2earn.chess.crypto

import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.ArgumentMatchers.isNull
import org.mockito.BDDMockito.given
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.ResponseCreator
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient
import org.web3j.utils.Numeric
import java.io.IOException
import java.math.BigDecimal

/**
 * A TRX withdrawal is claimed before it is broadcast, and only TronGrid's
 * refusal puts it back (EG-581).
 *
 * The sender broadcast first and then saved PROCESSING from the copy the
 * processor had listed. A reject that committed in between was written over,
 * and the money was handed back and sent. Now the row is claimed by a
 * conditional update once the transaction is signed: no claim, no broadcast.
 *
 * What the broadcast answers decides the rest. A refusal, which TronGrid
 * sends as HTTP 200 with an error code, or an HTTP 4xx, proves the
 * transaction did not get in: the claim is put back for the next tick. No
 * answer, a 5xx or a body that does not read proves nothing either way, as on
 * ETH (EG-514): putting it back would sign a second transaction while the
 * first may be on its way, so the row stays PROCESSING with its txID.
 *
 * TronGrid is a [MockRestServiceServer] behind the client the sender is
 * given; the withdrawals live in [WithdrawalRows].
 */
class CryptoTrxWithdrawalSenderTest {
    private val withdrawals = WithdrawalRows()
    private val repository = withdrawals.repository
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
        ).also { withdrawals.rows[5L] = it }

    private fun row() = withdrawals.rows[5L]!!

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

    private fun broadcastAnswers(answer: ResponseCreator) {
        tronGrid
            .expect(requestTo("$TRONGRID/wallet/broadcasttransaction"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(answer)
    }

    private fun claimed() = mockingDetails(repository).invocations.any { it.method.name == "claimForBroadcast" }

    @Test
    fun `a withdrawal no longer approved when it is signed is never broadcast`() {
        // Rejected by an admin after the processor listed it APPROVED.
        val listed = approved()
        withdrawals.rows[5L] = listed.copy(status = CryptoWithdrawalStatus.REJECTED)
        triggerAnswers()

        assertThatThrownBy { sender.send(listed) }
            .isInstanceOf(WithdrawalNoLongerApprovedException::class.java)
            .hasMessage("Withdrawal 5 is no longer approved; nothing was sent")

        // No further request was made: a broadcast would have failed the
        // server's expectations.
        tronGrid.verify()
        assertThat(row().status).isEqualTo(CryptoWithdrawalStatus.REJECTED)
        verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        verify(repository, never()).releaseClaim(anyLong(), anyString(), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    fun `a refused TRX broadcast goes back to approved`(answer: Answer) {
        approved()
        triggerAnswers()
        broadcastAnswers(answer.respond)

        assertThatThrownBy { sender.send(approved()) }.isInstanceOf(Exception::class.java)

        tronGrid.verify()
        assertThat(row().status).isEqualTo(CryptoWithdrawalStatus.APPROVED)
        assertThat(listOf(row().txHash, row().nonce, row().rawTx, row().submittedAt)).containsOnlyNulls()

        val writes = inOrder(repository)
        writes.verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        writes.verify(repository).releaseClaim(eq(5L), nn(eq(TX_ID)), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("noAnswers")
    fun `a TRX broadcast with no answer stays processing and is never sent again`(answer: Answer) {
        val listed = approved()
        triggerAnswers()
        broadcastAnswers(answer.respond)
        // The stale copy's second try below signs again; nothing more is expected.
        triggerAnswers()

        val sent = sender.send(listed)

        assertThat(sent.status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(sent.txHash).isEqualTo(TX_ID)
        assertThat(row().status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        assertThat(row().txHash).isEqualTo(TX_ID)
        verify(repository, never()).releaseClaim(anyLong(), anyString(), nn(any()))

        // Not APPROVED, so the next tick does not list it; and even the copy
        // listed before cannot send it again.
        assertThat(withdrawals.rows.values.filter { it.status == CryptoWithdrawalStatus.APPROVED }).isEmpty()

        assertThatThrownBy { sender.send(listed) }.isInstanceOf(WithdrawalNoLongerApprovedException::class.java)

        tronGrid.verify()
        assertThat(row().txHash).isEqualTo(TX_ID)
    }

    @Test
    fun `a refusal whose put-back fails still throws the refusal`() {
        approved()
        triggerAnswers()
        broadcastAnswers(withSuccess("""{"code":"SIGERROR","txid":"$TX_ID"}""", MediaType.APPLICATION_JSON))
        given(repository.releaseClaim(anyLong(), anyString(), nn(any()))).willThrow(IllegalStateException("connection lost"))

        // The refusal is what the processor logs: the failed put-back rides
        // along, it does not take the refusal's place.
        assertThatThrownBy { sender.send(approved()) }
            .hasMessageContaining("SIGERROR")
            .satisfies({ assertThat(it.suppressed.map { s -> s.message }).containsExactly("connection lost") })
    }

    @Test
    fun `a sent withdrawal is recorded with its txID`() {
        approved()
        triggerAnswers()
        broadcastAnswers { request ->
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
        assertThat(row().status).isEqualTo(CryptoWithdrawalStatus.PROCESSING)
        verify(repository).claimForBroadcast(eq(5L), nn(eq(TX_ID)), isNull(), isNull(), nn(any()), nn(any()))
        verify(repository, never()).releaseClaim(anyLong(), anyString(), nn(any()))
        verify(repository, never()).save(nn(any(CryptoWithdrawal::class.java)))
    }

    /** One way TronGrid may answer a broadcast, named for the test's display. */
    class Answer(
        private val name: String,
        val respond: ResponseCreator,
    ) {
        override fun toString() = name
    }

    companion object {
        private const val TRONGRID = "http://trongrid.test"
        private const val TX_ID = "7c2d4f0b9e1a3c5d7f9b1d3f5a7c9e1b3d5f7a9c1e3b5d7f9a1c3e5b7d9f1a3c"

        /** Any bytes sign; these are the signer test's. */
        private const val RAW_DATA_HEX = "0a02c1f722080102030405060708"

        private val HOT = "41" + "a".repeat(40)
        private val USDT = "41" + "c".repeat(40)
        private val RECIPIENT = "41" + "b".repeat(40)

        /** TronGrid's error bodies carry the node's message hex-encoded. */
        private fun hex(message: String) = Numeric.toHexStringNoPrefix(message.toByteArray())

        private fun json(body: String) = withSuccess(body, MediaType.APPLICATION_JSON)

        /** Answers that prove the transaction did not get into the node's pool. */
        @JvmStatic
        fun refusals() =
            listOf(
                Answer(
                    "HTTP 200, no result, a validation error",
                    json("""{"code":"CONTRACT_VALIDATE_ERROR","txid":"$TX_ID","message":"${hex("balance is not sufficient")}"}"""),
                ),
                Answer("HTTP 200, result false, out of bandwidth", json("""{"result":false,"code":"BANDWITH_ERROR","txid":"$TX_ID"}""")),
                Answer(
                    "HTTP 200, a transaction that did not parse",
                    json("""{"Error":"class org.tron.core.exception.BadItemException"}"""),
                ),
                Answer("HTTP 400", withBadRequest()),
            )

        /** Answers that prove nothing either way: the transaction may be on its way. */
        @JvmStatic
        fun noAnswers() =
            listOf(
                Answer("no answer: the read timed out", { throw IOException("read timed out") }),
                Answer("HTTP 503", withStatus(HttpStatus.SERVICE_UNAVAILABLE)),
                Answer("HTTP 504", withStatus(HttpStatus.GATEWAY_TIMEOUT)),
                Answer("HTTP 200, a body cut short", json("""{"result":tr""")),
                Answer("HTTP 200, neither a result nor an error", json("""{}""")),
                Answer("HTTP 200, the node already has it", json("""{"code":"DUP_TRANSACTION_ERROR","txid":"$TX_ID"}""")),
                Answer(
                    "HTTP 200, pooled but not relayed",
                    json("""{"code":"NOT_ENOUGH_EFFECTIVE_CONNECTION","txid":"$TX_ID","message":"${hex("P2P broadcast failed.")}"}"""),
                ),
                Answer("HTTP 200, an error the node could raise after pooling it", json("""{"code":"OTHER_ERROR","txid":"$TX_ID"}""")),
                Answer("HTTP 200, an error code this sender does not know", json("""{"code":"SOMETHING_NEW","txid":"$TX_ID"}""")),
            )
    }
}
