package com.playchess2earn.chess.crypto.config

import com.playchess2earn.chess.crypto.CryptoProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.Collections
import kotlin.concurrent.thread

/**
 * TronGrid is called from the deposit monitor, the sweep and the withdrawals,
 * every one a scheduled job (EG-520). A node that takes the connection and
 * never answers held that job's thread, and its cluster lock, for good: the
 * request factory Boot's builder comes with sets no read timeout at all.
 */
class Web3ConfigTest {
    @Test
    @Timeout(20)
    fun `a TronGrid call nobody answers gives up after the request timeout`() {
        ServerSocket(0).use { silent ->
            // Takes every connection and never writes a byte: a stalled node.
            val held = Collections.synchronizedList(mutableListOf<Socket>())
            thread(isDaemon = true) { runCatching { while (true) held += silent.accept() } }

            val properties =
                CryptoProperties(
                    networks =
                        CryptoProperties.Networks(
                            trx =
                                CryptoProperties.Network(
                                    apiUrl = "http://127.0.0.1:${silent.localPort}",
                                    requestTimeout = Duration.ofMillis(500),
                                ),
                        ),
                )
            // The builder as Boot hands it over: its request factory has no read
            // timeout of its own, unlike Spring's bare default.
            val builder = RestClient.builder().requestFactory(ClientHttpRequestFactoryBuilder.detect().build())
            val client = Web3Config(properties).trxRestClient(builder)
            val started = System.nanoTime()

            assertThatThrownBy {
                client
                    .get()
                    .uri("/wallet/getnowblock")
                    .retrieve()
                    .body(String::class.java)
            }.isInstanceOf(ResourceAccessException::class.java)
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5))

            held.forEach(Socket::close)
        }
    }

    @Test
    @Timeout(20)
    fun `an ETH call to a node that trickles its answer gives up after the request timeout`() {
        // EG-514: the hot wallet's cluster lock is held across node calls, so
        // its lease must outlast them, and that needs a bound on each whole
        // call. OkHttp's own read timeout restarts with every byte: a node
        // that sends one every 100 ms never trips it.
        ServerSocket(0).use { node ->
            thread(isDaemon = true) {
                runCatching {
                    node.accept().use { socket ->
                        val out = socket.getOutputStream()

                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100000\r\n\r\n".toByteArray())
                        while (true) {
                            out.write(' '.code)
                            out.flush()
                            Thread.sleep(100)
                        }
                    }
                }
            }

            val properties =
                CryptoProperties(
                    networks =
                        CryptoProperties.Networks(
                            eth =
                                CryptoProperties.Network(
                                    rpcUrl = "http://127.0.0.1:${node.localPort}",
                                    requestTimeout = Duration.ofMillis(500),
                                ),
                        ),
                )
            val web3j = Web3Config(properties).ethWeb3j()
            val started = System.nanoTime()

            assertThatThrownBy { web3j.ethBlockNumber().send() }.isInstanceOf(IOException::class.java)
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5))
        }
    }
}
