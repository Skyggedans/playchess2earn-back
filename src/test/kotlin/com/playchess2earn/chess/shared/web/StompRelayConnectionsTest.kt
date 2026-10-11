package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.web.ArtemisBalancerCapacityTest.Companion.TARGET_SESSIONS
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.messaging.Message
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler
import org.springframework.messaging.simp.stomp.StompBrokerRelayMessageHandler
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ExecutorSubscribableChannel
import org.springframework.messaging.support.MessageBuilder
import org.springframework.messaging.tcp.ReconnectStrategy
import org.springframework.messaging.tcp.TcpConnection
import org.springframework.messaging.tcp.TcpConnectionHandler
import org.springframework.messaging.tcp.TcpOperations
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * The relay's connections to the broker, counted per replica (EG-506).
 *
 * Every client STOMP session is one of them, and in prod each one passes the
 * `artemis` balancer: their sum over the replicas is what
 * [ArtemisBalancerCapacityTest] sizes the balancer for, and what
 * `monitoring/alerts.yml` watches before the ceiling comes into sight.
 *
 * Spring's own [StompBrokerRelayMessageHandler], over a broker in memory that
 * answers every CONNECT with CONNECTED, the way Artemis does.
 */
class StompRelayConnectionsTest {
    private val registry = SimpleMeterRegistry()

    private val broker = InMemoryBroker()

    private val relay =
        StompBrokerRelayMessageHandler(
            ExecutorSubscribableChannel(),
            ExecutorSubscribableChannel(),
            ExecutorSubscribableChannel(),
            listOf("/topic"),
        ).apply {
            tcpClient = broker
            start()
        }

    @AfterEach
    fun stop() = relay.stop()

    @Test
    fun `the gauge follows client sessions as they open and close, beside the relay's own`() {
        StompRelayConnections(registry, listOf(relay))

        repeat(5) { connect("s$it") }

        assertThat(gauge()).isEqualTo(6.0)

        disconnect("s0")
        disconnect("s1")

        assertThat(gauge()).isEqualTo(4.0)

        repeat(3) { connect("t$it") }

        assertThat(gauge()).isEqualTo(7.0)
    }

    /** What a failover does to every client session: the broker side goes away. */
    @Test
    fun `a session whose connection the broker closed is no longer counted`() {
        StompRelayConnections(registry, listOf(relay))
        repeat(3) { connect("s$it") }

        broker.close("s1")

        assertThat(gauge()).isEqualTo(3.0)
    }

    @Test
    fun `a replica on the in-memory broker has no relay to count`() {
        StompRelayConnections(
            registry,
            listOf(
                SimpleBrokerMessageHandler(
                    ExecutorSubscribableChannel(),
                    ExecutorSubscribableChannel(),
                    ExecutorSubscribableChannel(),
                    listOf("/topic"),
                ),
            ),
        )

        assertThat(registry.find(StompRelayConnections.METRIC).gauge()).isNull()
    }

    /**
     * Prometheus scrapes each replica on its own, so the sum is the cluster's,
     * and four fifths of the target leaves time to act before reconnects fail.
     */
    @Test
    fun `an alert fires when the cluster holds four fifths of its target for five minutes`() {
        val rules = alertRules().filter { it["alert"] == "StompSessionsNearCeiling" }
        assertThat(rules).describedAs("rules named StompSessionsNearCeiling").hasSize(1)
        val rule = rules.single()
        val series = StompRelayConnections.METRIC.replace('.', '_')

        assertThat(rule["expr"].toString().filterNot(Char::isWhitespace)).isEqualTo("sum($series)>${TARGET_SESSIONS * 4 / 5}")
        assertThat(rule["for"]).isEqualTo("5m")
    }

    private fun gauge(): Double? = registry.find(StompRelayConnections.METRIC).gauge()?.value()

    private fun connect(session: String) = relay.handleMessage(frame(StompCommand.CONNECT, session))

    private fun disconnect(session: String) = relay.handleMessage(frame(StompCommand.DISCONNECT, session))

    private fun frame(
        command: StompCommand,
        session: String,
    ): Message<ByteArray> {
        val accessor = StompHeaderAccessor.create(command)
        accessor.sessionId = session
        accessor.setAcceptVersion("1.2")

        return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
    }

    private fun alertRules(): List<Map<*, *>> =
        (Yaml().load<Map<*, *>>(File("monitoring/alerts.yml").readText())["groups"] as List<*>)
            .flatMap { (it as Map<*, *>)["rules"] as List<*> }
            .map { it as Map<*, *> }

    /**
     * A broker that accepts every connection and answers each CONNECT, so
     * the relay's system session makes it available and each client session
     * gets its own connection; [close] drops one from the broker's side.
     */
    private class InMemoryBroker : TcpOperations<ByteArray> {
        private val bySession = ConcurrentHashMap<String, TcpConnectionHandler<ByteArray>>()

        fun close(session: String) = bySession.getValue(session).afterConnectionClosed()

        override fun connectAsync(handler: TcpConnectionHandler<ByteArray>): CompletableFuture<Void> {
            handler.afterConnected(Connection(handler))

            return CompletableFuture.completedFuture(null)
        }

        override fun connectAsync(
            handler: TcpConnectionHandler<ByteArray>,
            strategy: ReconnectStrategy,
        ): CompletableFuture<Void> = connectAsync(handler)

        override fun shutdownAsync(): CompletableFuture<Void> = CompletableFuture.completedFuture(null)

        private inner class Connection(
            private val handler: TcpConnectionHandler<ByteArray>,
        ) : TcpConnection<ByteArray> {
            override fun sendAsync(message: Message<ByteArray>): CompletableFuture<Void> {
                val sent = StompHeaderAccessor.wrap(message)

                if (sent.command == StompCommand.CONNECT || sent.command == StompCommand.STOMP) {
                    bySession[sent.sessionId ?: StompBrokerRelayMessageHandler.SYSTEM_SESSION_ID] = handler
                    handler.handleMessage(connected())
                }

                return CompletableFuture.completedFuture(null)
            }

            override fun onReadInactivity(
                runnable: Runnable,
                duration: Long,
            ) = Unit

            override fun onWriteInactivity(
                runnable: Runnable,
                duration: Long,
            ) = Unit

            override fun close() = Unit
        }

        private fun connected(): Message<ByteArray> {
            val accessor = StompHeaderAccessor.create(StompCommand.CONNECTED)
            accessor.setLeaveMutable(true)

            return MessageBuilder.createMessage(ByteArray(0), accessor.messageHeaders)
        }
    }
}
